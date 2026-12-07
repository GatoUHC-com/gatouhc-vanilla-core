package net.kryven.proxy.voice;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import org.slf4j.Logger;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Netzwerkweiter Simple-Voice-Chat-Server IM PROXY (ein UDP-Port fuer alle Backends).
 *
 * <p>WARUM: Das Minestom-Voice-Modul (dev.lu15) laeuft pro Backend, kennt nur dessen Spieler und hat KEINE Gruppen. Hier
 * liegt der Voice-Server im Velocity-Proxy: der Client verbindet sich einmal per UDP, bleibt beim Server-Wechsel verbunden,
 * und Gruppen gelten netzwerkweit. Die Backends sehen die {@code voicechat:*}-Plugin-Nachrichten nie (werden hier als
 * "handled" abgefangen).
 *
 * <p>Protokoll (aus dem Simple-Voice-Chat-Minestom-Modul abgelesen, Kompatibilitaetsversion 18):
 * <ul>
 *   <li>MC-Kanaele {@code voicechat:request_secret|update_state|create_group|set_group|leave_group} (Client -&gt; Server),
 *       {@code secret|states|state|remove_state|add_group|remove_group|joined_group} (Server -&gt; Client).</li>
 *   <li>UDP: Client -&gt; Server {@code [0xFF][UUID Spieler][VarInt-Laenge][AES(IV16 + CBC/PKCS5, Schluessel = Secret-UUID)]},
 *       Server -&gt; Client {@code [0xFF][VarInt-Laenge][AES(...)]}. Klartext: {@code [Typ][Felder]}, Typen 1 Mikrofon,
 *       3 Gruppen-Ton, 5 Authenticate, 6 AuthAck, 8 KeepAlive, 9 ConnectionCheck, 10 ConnectionCheckAck.</li>
 * </ul>
 * Bewusst NICHT enthalten: Naeheaudio (der Proxy kennt keine Positionen) - es wird nur innerhalb von Gruppen gesprochen.
 */
public final class VoiceRelay {

    private static final int COMPAT_VERSION_MIN = 18;
    private static final int COMPAT_VERSION_MAX = 20;
    private static final MinecraftChannelIdentifier REQUEST_SECRET = id("request_secret");
    private static final MinecraftChannelIdentifier UPDATE_STATE = id("update_state");
    private static final MinecraftChannelIdentifier CREATE_GROUP = id("create_group");
    private static final MinecraftChannelIdentifier SET_GROUP = id("set_group");
    private static final MinecraftChannelIdentifier LEAVE_GROUP = id("leave_group");
    private static final MinecraftChannelIdentifier SECRET = id("secret");
    private static final MinecraftChannelIdentifier STATES = id("states");
    private static final MinecraftChannelIdentifier STATE = id("state");
    private static final MinecraftChannelIdentifier REMOVE_STATE = id("remove_state");
    private static final MinecraftChannelIdentifier ADD_GROUP = id("add_group");
    private static final MinecraftChannelIdentifier REMOVE_GROUP = id("remove_group");
    private static final MinecraftChannelIdentifier JOINED_GROUP = id("joined_group");

    private static MinecraftChannelIdentifier id(String name) {
        return MinecraftChannelIdentifier.create("voicechat", name);
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final class VPlayer {
        final UUID id;
        final String name;
        final Player player;
        final UUID secret = UUID.randomUUID();
        final UUID connectionId = UUID.randomUUID();
        volatile int protocolVersion = 20;
        volatile boolean disabled;
        volatile UUID group;
        volatile SocketAddress address;
        volatile long lastKeepAlive;

        VPlayer(Player player) {
            this.id = player.getUniqueId();
            this.name = player.getUsername();
            this.player = player;
        }

        boolean connected() { return address != null; }
        boolean isGcmV20() { return protocolVersion >= 19; }
    }

    private static final class VGroup {
        final UUID id = UUID.randomUUID();
        final String name;
        final String password;
        final short type;
        final Set<UUID> members = ConcurrentHashMap.newKeySet();

        VGroup(String name, String password, short type) {
            this.name = name;
            this.password = password;
            this.type = type;
        }
    }

    private final ProxyServer server;
    private final Logger logger;
    private final int port;
    private final String publicAddress;
    private final Map<UUID, VPlayer> players = new ConcurrentHashMap<>();
    private final Map<UUID, VPlayer> byConnectionId = new ConcurrentHashMap<>();
    private final Map<SocketAddress, VPlayer> byAddress = new ConcurrentHashMap<>();
    private final Map<UUID, VGroup> groups = new ConcurrentHashMap<>();

    /**
     * Nahbereich (Positional Audio): jeder Backend-Server meldet die Position seiner Spieler ueber kryven:voicepos
     * (Welt-UUID + x/y/z). Der Proxy leitet Sprache nur an Spieler, die in derselben Welt und hoechstens 48 Bloecke
     * entfernt stehen. Positionen, die aelter als 2 s sind, gelten als unbekannt (Spieler laeuft gerade zwischen Servern).
     */
    private record Pos(UUID world, double x, double y, double z, long ts) {}
    private static final double RANGE = 48.0;
    private static final long POS_FRESH_MS = 2000;
    private final Map<UUID, Pos> positions = new ConcurrentHashMap<>();
    private volatile DatagramSocket socket;

    public VoiceRelay(ProxyServer server, Logger logger, int port, String publicAddress) {
        this.server = server;
        this.logger = logger;
        this.port = port;
        this.publicAddress = publicAddress == null ? "" : publicAddress;
    }

    private static final MinecraftChannelIdentifier VOICEPOS = MinecraftChannelIdentifier.create("kryven", "voicepos");

    /** Kanaele registrieren, UDP-Socket oeffnen, Empfangs- und KeepAlive-Thread starten. */
    public void start(Object plugin) {
        server.getChannelRegistrar().register(
                REQUEST_SECRET, UPDATE_STATE, CREATE_GROUP, SET_GROUP, LEAVE_GROUP,
                SECRET, STATES, STATE, REMOVE_STATE, ADD_GROUP, REMOVE_GROUP, JOINED_GROUP,
                VOICEPOS);
        server.getEventManager().register(plugin, this);
        try {
            socket = new DatagramSocket(new InetSocketAddress("0.0.0.0", port));
        } catch (Exception e) {
            logger.error("[Voice] UDP-Port {} konnte nicht geoeffnet werden - Voice-Chat bleibt aus: {}", port, e.toString());
            return;
        }
        Thread.ofVirtual().name("voice-receive").start(this::receiveLoop);
        Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "voice-keepalive"))
                .scheduleAtFixedRate(this::keepAliveTick, 1, 1, TimeUnit.SECONDS);
        logger.info("[Voice] Voice-Server laeuft auf UDP {} (public: {})", port, publicAddress.isBlank() ? "-" : publicAddress);
    }

    // ------------------------------------------------------------------ Minecraft-Kanaele

    @Subscribe
    public void onPluginMessage(PluginMessageEvent event) {
        var ident = event.getIdentifier();
        if (ident instanceof MinecraftChannelIdentifier pm && pm.getNamespace().equals("kryven") && pm.getName().equals("voicepos")) {
            event.setResult(PluginMessageEvent.ForwardResult.handled());
            Player src = switch (event.getSource()) {
                case Player p -> p;
                case ServerConnection sc -> sc.getPlayer();
                default -> null;
            };
            if (src != null) onPosition(src, event.getData());
            return;
        }
        if (!(ident instanceof MinecraftChannelIdentifier mc) || !mc.getNamespace().equals("voicechat")) return;
        if (!(event.getSource() instanceof Player player)) return;
        event.setResult(PluginMessageEvent.ForwardResult.handled()); // Backends sollen das nie sehen
        try {
            R r = new R(event.getData());
            switch (mc.getName()) {
                case "request_secret" -> handshake(player, r.i32());
                case "update_state" -> updateState(player, r.bool());
                case "create_group" -> createGroup(player, r.str(), r.str(), r.i16());
                case "set_group" -> joinGroup(player, r.uuid(), r.str());
                case "leave_group" -> leaveGroup(player);
                default -> { }
            }
        } catch (Exception e) {
            logger.debug("[Voice] Plugin-Nachricht {} fehlerhaft: {}", mc.getName(), e.toString());
        }
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        positions.remove(event.getPlayer().getUniqueId());
        VPlayer vp = players.remove(event.getPlayer().getUniqueId());
        if (vp == null) return;
        byConnectionId.remove(vp.connectionId);
        if (vp.address != null) byAddress.remove(vp.address);
        removeFromGroup(vp);
        W w = new W();
        w.uuid(vp.id);
        broadcast(REMOVE_STATE, w.bytes());
    }

    private void handshake(Player player, int version) {
        logger.info("[Voice] Handshake from {} (v{}) -> udp={} host={}", player.getUsername(), version, port, publicAddress.isBlank() ? "<auto>" : publicAddress);
        if (version < COMPAT_VERSION_MIN || version > COMPAT_VERSION_MAX) {
            logger.warn("[Voice] {} nutzt Voice-Protokollversion {} (unterstuetzt {}-{})", player.getUsername(), version, COMPAT_VERSION_MIN, COMPAT_VERSION_MAX);
        }
        // Bei jedem Request (auch nach Server-Wechsel) dasselbe Secret & ConnectionId erneut senden.
        VPlayer vp = players.computeIfAbsent(player.getUniqueId(), u -> {
            VPlayer created = new VPlayer(player);
            byConnectionId.put(created.connectionId, created);
            return created;
        });
        vp.protocolVersion = version;
        W w = new W();
        w.uuid(vp.secret);
        if (vp.isGcmV20()) {
            w.uuid(vp.connectionId); // Simple Voice Chat v19/v20 SecretPacket enthaelt connectionId!
        }
        w.i32(port);
        w.uuid(vp.id);
        w.b(0); // Codec VOIP
        w.i32(1024); // MTU
        w.f64(48.0); // Distanz (Naeheaudio via kryven:voicepos)
        w.i32(1000); // KeepAlive-Intervall ms
        w.bool(true); // Gruppen aktiv
        w.str(publicAddress);
        w.bool(false); // keine Aufnahme
        player.sendPluginMessage(SECRET, w.bytes());
    }

    private void updateState(Player player, boolean disabled) {
        VPlayer vp = players.get(player.getUniqueId());
        if (vp == null) return;
        vp.disabled = disabled;
        broadcastState(vp);
    }

    private void createGroup(Player player, String name, String password, short type) {
        VPlayer vp = players.get(player.getUniqueId());
        if (vp == null) return;
        if (name == null || name.isBlank() || name.length() > 24) return;
        removeFromGroup(vp);
        VGroup g = new VGroup(name, password == null ? "" : password, type);
        groups.put(g.id, g);
        W w = new W();
        writeGroup(w, g);
        broadcast(ADD_GROUP, w.bytes());
        enter(vp, g);
    }

    private void joinGroup(Player player, UUID id, String password) {
        VPlayer vp = players.get(player.getUniqueId());
        VGroup g = groups.get(id);
        if (vp == null || g == null) return;
        if (!g.password.isEmpty() && !g.password.equals(password == null ? "" : password)) {
            W w = new W();
            w.optUuid(null);
            w.bool(true); // falsches Passwort
            vp.player.sendPluginMessage(JOINED_GROUP, w.bytes());
            return;
        }
        removeFromGroup(vp);
        enter(vp, g);
    }

    private void leaveGroup(Player player) {
        VPlayer vp = players.get(player.getUniqueId());
        if (vp == null) return;
        removeFromGroup(vp);
        W w = new W();
        w.optUuid(null);
        w.bool(false);
        vp.player.sendPluginMessage(JOINED_GROUP, w.bytes());
        broadcastState(vp);
    }

    private void enter(VPlayer vp, VGroup g) {
        g.members.add(vp.id);
        vp.group = g.id;
        W w = new W();
        w.optUuid(g.id);
        w.bool(false);
        vp.player.sendPluginMessage(JOINED_GROUP, w.bytes());
        broadcastState(vp);
    }

    /** Gruppe verlassen; leere Gruppen verschwinden und werden allen als entfernt gemeldet. */
    private void removeFromGroup(VPlayer vp) {
        UUID gid = vp.group;
        vp.group = null;
        if (gid == null) return;
        VGroup g = groups.get(gid);
        if (g == null) return;
        g.members.remove(vp.id);
        if (g.members.isEmpty()) {
            groups.remove(gid);
            W w = new W();
            w.uuid(gid);
            broadcast(REMOVE_GROUP, w.bytes());
        }
    }

    private static void writeGroup(W w, VGroup g) {
        w.uuid(g.id);
        w.str(g.name);
        w.bool(!g.password.isEmpty());
        w.bool(false); // persistent
        w.bool(false); // hidden
        w.i16(g.type);
    }

    private static void writeState(W w, VPlayer vp) {
        w.bool(vp.disabled);
        w.bool(false); // disconnected
        w.uuid(vp.id);
        w.str(vp.name);
        w.optUuid(vp.group);
    }

    private void broadcastState(VPlayer vp) {
        W w = new W();
        writeState(w, vp);
        broadcast(STATE, w.bytes());
    }

    private void broadcast(MinecraftChannelIdentifier channel, byte[] data) {
        for (VPlayer p : players.values()) {
            if (p.connected()) p.player.sendPluginMessage(channel, data);
        }
    }

    // ------------------------------------------------------------------ UDP

    private void receiveLoop() {
        byte[] buf = new byte[4096];
        while (socket != null && !socket.isClosed()) {
            try {
                DatagramPacket dp = new DatagramPacket(buf, buf.length);
                socket.receive(dp);
                byte[] data = new byte[dp.getLength()];
                System.arraycopy(buf, 0, data, 0, dp.getLength());
                handleUdp(data, dp.getSocketAddress());
            } catch (Exception e) {
                if (socket == null || socket.isClosed()) return;
                logger.debug("[Voice] UDP-Fehler: {}", e.toString());
            }
        }
    }

    private void handleUdp(byte[] data, SocketAddress from) throws Exception {
        R r = new R(data);
        if (r.b() != (byte) 0xFF) return;
        UUID headerId = r.uuid();
        VPlayer vp = byConnectionId.get(headerId);
        if (vp == null) vp = players.get(headerId);
        if (vp == null) return;
        byte[] plain = decrypt(vp.secret, r.byteArray(), vp.isGcmV20());
        R p = new R(plain);
        int type = p.b();
        switch (type) {
            case 5 -> { // Authenticate: v18 sendet (playerUUID, secretUUID), v19/v20 ist leer (AES-GCM authentifiziert selbst)
                if (!vp.isGcmV20()) {
                    p.uuid();
                    UUID secret = p.uuid();
                    if (!secret.equals(vp.secret)) {
                        logger.warn("[Voice] {} sendete ein falsches Secret", vp.name);
                        return;
                    }
                }
                if (vp.address != null) byAddress.remove(vp.address);
                vp.address = from;
                byAddress.put(from, vp);
                vp.lastKeepAlive = System.currentTimeMillis();
                send(vp, 6, new byte[0]);
            }
            case 9 -> { // ConnectionCheck: Gegenstelle antwortet, Spielerzustaende + Gruppen schicken
                if (!sameAddress(vp, from)) return;
                send(vp, 10, new byte[0]);
                for (VGroup g : groups.values()) {
                    W gw = new W();
                    writeGroup(gw, g);
                    vp.player.sendPluginMessage(ADD_GROUP, gw.bytes());
                }
                Collection<VPlayer> others = new ArrayList<>();
                for (VPlayer o : players.values()) if (o.connected() && o != vp) others.add(o);
                W w = new W();
                w.i32(others.size());
                for (VPlayer o : others) writeState(w, o);
                vp.player.sendPluginMessage(STATES, w.bytes());
                broadcastState(vp);
                logger.info("[Voice] {} ist dem Voice-Chat beigetreten", vp.name);
            }
            case 8 -> { // KeepAlive
                if (sameAddress(vp, from)) vp.lastKeepAlive = System.currentTimeMillis();
            }
            case 1 -> { // Mikrofon: Daten, Sequenz, fluestern
                if (!sameAddress(vp, from) || vp.disabled) return;
                var nicks = net.kryven.proxy.nick.NickService.INSTANCE;
                if (nicks != null && nicks.isNicked(vp.player)) return; // Genickte duerfen nicht sprechen
                byte[] audio = p.byteArray();
                long seq = p.i64();
                boolean whisper = p.bool();
                relayGroup(vp, audio, seq, whisper);
                relayProximity(vp, audio, seq, whisper);
            }
            default -> { }
        }
    }

    /** Position eines Spielers vom Backend (siehe kryven:voicepos). */
    private void onPosition(Player player, byte[] data) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            UUID world = new UUID(in.readLong(), in.readLong());
            double x = in.readDouble(), y = in.readDouble(), z = in.readDouble();
            boolean allowed = in.available() <= 0 || in.readBoolean();
            if (!allowed) {
                positions.remove(player.getUniqueId());
                return;
            }
            positions.put(player.getUniqueId(), new Pos(world, x, y, z, System.currentTimeMillis()));
        } catch (IOException ignored) {
            // kaputte Nachricht - die naechste kommt in 200 ms
        }
    }

    private Pos fresh(UUID id) {
        Pos p = positions.get(id);
        return p == null || System.currentTimeMillis() - p.ts() > POS_FRESH_MS ? null : p;
    }

    /**
     * Nahbereich (Typ 2 = PlayerSoundPacket): an alle in derselben Welt innerhalb {@link #RANGE} Bloecken, die nicht
     * schon ueber die Gruppe hoeren. Die Distanz geht mit, der Client macht die Lautstaerke-Daempfung.
     */
    private void relayProximity(VPlayer sender, byte[] audio, long seq, boolean whisper) {
        Pos s = fresh(sender.id);
        if (s == null) return;
        for (VPlayer t : players.values()) {
            if (t == sender || !t.connected() || t.disabled) continue;
            if (sender.group != null && sender.group.equals(t.group)) continue;
            Pos p = fresh(t.id);
            if (p == null || !p.world().equals(s.world())) continue;
            double dx = p.x() - s.x(), dy = p.y() - s.y(), dz = p.z() - s.z();
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (d > RANGE) continue;
            W w = new W();
            w.uuid(new UUID(0L, 0L)); // Kanal: kein Gruppen-Kanal
            w.uuid(sender.id);
            w.byteArray(audio);
            w.i64(seq);
            w.i32(Float.floatToIntBits((float) d));
            w.b(whisper ? 1 : 0);
            send(t, 2, w.bytes());
        }
    }

    private boolean sameAddress(VPlayer vp, SocketAddress from) {
        return vp.address != null && vp.address.equals(from);
    }

    /** Gruppen-Ton (Typ 3): an alle ANDEREN Mitglieder der Gruppe, die verbunden und nicht stummgeschaltet sind. */
    private void relayGroup(VPlayer sender, byte[] audio, long seq, boolean whisper) {
        UUID gid = sender.group;
        if (gid == null) return;
        VGroup g = groups.get(gid);
        if (g == null) return;
        W w = new W();
        w.uuid(g.id);
        w.uuid(sender.id);
        w.byteArray(audio);
        w.i64(seq);
        w.b(whisper ? 1 : 0); // Flags: Bit0 fluestern, Bit1 Kategorie (hier keine)
        byte[] payload = w.bytes();
        for (UUID member : g.members) {
            if (member.equals(sender.id)) continue;
            VPlayer t = players.get(member);
            if (t == null || !t.connected() || t.disabled) continue;
            send(t, 3, payload);
        }
    }

    private void keepAliveTick() {
        long now = System.currentTimeMillis();
        for (VPlayer vp : players.values()) {
            if (!vp.connected()) continue;
            if (now - vp.lastKeepAlive > 10_000) {
                logger.warn("[Voice] {} hat keinen KeepAlive mehr gesendet - Verbindung verworfen", vp.name);
                byAddress.remove(vp.address);
                vp.address = null;
                continue;
            }
            send(vp, 8, new byte[0]);
        }
    }

    /** Server -&gt; Client: {@code [0xFF][VarInt-Laenge][AES(Typ + Felder)]}. */
    private void send(VPlayer vp, int type, byte[] payload) {
        SocketAddress to = vp.address;
        DatagramSocket s = socket;
        if (to == null || s == null) return;
        try {
            byte[] plain = new byte[payload.length + 1];
            plain[0] = (byte) type;
            System.arraycopy(payload, 0, plain, 1, payload.length);
            W w = new W();
            w.b(0xFF);
            w.byteArray(encrypt(vp.secret, plain, vp.isGcmV20()));
            byte[] out = w.bytes();
            s.send(new DatagramPacket(out, out.length, to));
        } catch (Exception e) {
            logger.debug("[Voice] Senden an {} fehlgeschlagen: {}", vp.name, e.toString());
        }
    }

    // ------------------------------------------------------------------ AES (v19/v20: AES/GCM/NoPadding 12B IV, v18: AES/CBC/PKCS5Padding 16B IV)

    private static SecretKeySpec key(UUID secret) {
        ByteBuffer b = ByteBuffer.allocate(16);
        b.putLong(secret.getMostSignificantBits());
        b.putLong(secret.getLeastSignificantBits());
        return new SecretKeySpec(b.array(), "AES");
    }

    private static byte[] encrypt(UUID secret, byte[] data, boolean gcm) throws Exception {
        byte[] iv = new byte[gcm ? 12 : 16];
        RANDOM.nextBytes(iv);
        Cipher c = Cipher.getInstance(gcm ? "AES/GCM/NoPadding" : "AES/CBC/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, key(secret), gcm ? new GCMParameterSpec(128, iv) : new IvParameterSpec(iv));
        byte[] enc = c.doFinal(data);
        byte[] out = new byte[iv.length + enc.length];
        System.arraycopy(iv, 0, out, 0, iv.length);
        System.arraycopy(enc, 0, out, iv.length, enc.length);
        return out;
    }

    private static byte[] decrypt(UUID secret, byte[] data, boolean gcm) throws Exception {
        int ivLen = gcm ? 12 : 16;
        byte[] iv = new byte[ivLen];
        System.arraycopy(data, 0, iv, 0, ivLen);
        byte[] enc = new byte[data.length - ivLen];
        System.arraycopy(data, ivLen, enc, 0, enc.length);
        Cipher c = Cipher.getInstance(gcm ? "AES/GCM/NoPadding" : "AES/CBC/PKCS5Padding");
        c.init(Cipher.DECRYPT_MODE, key(secret), gcm ? new GCMParameterSpec(128, iv) : new IvParameterSpec(iv));
        return c.doFinal(enc);
    }

    // ------------------------------------------------------------------ Buffer-Helfer (Minecraft-Netzwerkformat)

    private static final class W {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        void b(int v) { out.write(v); }
        void bool(boolean v) { out.write(v ? 1 : 0); }
        void i16(int v) { out.write(v >>> 8); out.write(v); }
        void i32(int v) { out.write(v >>> 24); out.write(v >>> 16); out.write(v >>> 8); out.write(v); }
        void i64(long v) { i32((int) (v >>> 32)); i32((int) v); }
        void f64(double v) { i64(Double.doubleToLongBits(v)); }
        void uuid(UUID u) { i64(u.getMostSignificantBits()); i64(u.getLeastSignificantBits()); }
        void optUuid(UUID u) { bool(u != null); if (u != null) uuid(u); }

        void varInt(int v) {
            while ((v & ~0x7F) != 0) { out.write((v & 0x7F) | 0x80); v >>>= 7; }
            out.write(v);
        }

        void str(String s) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            varInt(b.length);
            out.write(b, 0, b.length);
        }

        void byteArray(byte[] b) {
            varInt(b.length);
            out.write(b, 0, b.length);
        }

        byte[] bytes() { return out.toByteArray(); }
    }

    private static final class R {
        private final ByteBuffer buf;

        R(byte[] data) { this.buf = ByteBuffer.wrap(data); }

        byte b() { return buf.get(); }
        boolean bool() { return buf.get() != 0; }
        short i16() { return buf.getShort(); }
        int i32() { return buf.getInt(); }
        long i64() { return buf.getLong(); }
        UUID uuid() { return new UUID(buf.getLong(), buf.getLong()); }

        int varInt() {
            int v = 0, shift = 0;
            byte x;
            do {
                x = buf.get();
                v |= (x & 0x7F) << shift;
                shift += 7;
            } while ((x & 0x80) != 0 && shift < 35);
            return v;
        }

        String str() {
            byte[] b = new byte[varInt()];
            buf.get(b);
            return new String(b, StandardCharsets.UTF_8);
        }

        byte[] byteArray() {
            byte[] b = new byte[varInt()];
            buf.get(b);
            return b;
        }
    }
}
