package net.kryven.duels.combat;

import net.minestom.server.MinecraftServer;
import rocks.minestom.crafting.CraftingManager;
import rocks.minestom.crafting.listener.CraftingCloseListener;
import rocks.minestom.crafting.listener.CraftingGridListener;
import rocks.minestom.crafting.listener.CraftingPlayerDisconnectListener;
import rocks.minestom.crafting.listener.CraftingPlayerSpawnListener;
import rocks.minestom.crafting.listener.CraftingShiftClickListener;
import rocks.minestom.crafting.listener.CraftingTableListener;

import java.io.InputStream;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;

/**
 * Installs 1:1 vibenilla/crafting (real 2x2 inventory + 3x3 Crafting Table grids)
 * with ALL 2,100+ official Vanilla Minecraft recipes & item tags bundled in /vanilla-data.
 */
public final class VibenillaCrafting {

    private static boolean installed;

    private VibenillaCrafting() {}

    public static void install() {
        if (installed) return;
        installed = true;
        try {
            Path dataDir = extractBundledVanillaData();
            CraftingManager manager = new CraftingManager(dataDir);
            var h = MinecraftServer.getGlobalEventHandler();
            h.addListener(new CraftingPlayerSpawnListener(manager));
            h.addListener(new CraftingPlayerDisconnectListener(manager));
            h.addListener(new CraftingTableListener(manager));
            h.addListener(new CraftingGridListener(manager));
            h.addListener(new CraftingShiftClickListener(manager));
            h.addListener(new CraftingCloseListener(manager));
        } catch (Throwable t) {
            System.err.println("[VibenillaCrafting] Failed to init vibenilla/crafting, falling back to menu: " + t);
            t.printStackTrace();
            Crafting.install();
        }
    }

    private static Path extractBundledVanillaData() throws Exception {
        Path out = Files.createTempDirectory("gatouhc-vanilla-data");
        out.toFile().deleteOnExit();
        var url = VibenillaCrafting.class.getResource("/vanilla-data/recipe");
        if (url == null) throw new IllegalStateException("/vanilla-data/recipe missing from JAR");

        URI uri = url.toURI();
        if ("jar".equals(uri.getScheme())) {
            try (FileSystem fs = FileSystems.newFileSystem(uri, Collections.emptyMap())) {
                copyTree(fs.getPath("/vanilla-data"), out);
            }
        } else {
            Path base = Path.of(uri).getParent();
            copyTree(base, out);
        }
        return out;
    }

    private static void copyTree(Path srcRoot, Path dstRoot) throws Exception {
        try (var stream = Files.walk(srcRoot)) {
            for (Path p : stream.toList()) {
                Path rel = srcRoot.relativize(p);
                Path target = dstRoot.resolve(rel.toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    try (InputStream in = Files.newInputStream(p)) {
                        Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        }
    }
}
