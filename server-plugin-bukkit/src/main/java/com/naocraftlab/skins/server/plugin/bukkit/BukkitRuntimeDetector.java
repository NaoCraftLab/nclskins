package com.naocraftlab.skins.server.plugin.bukkit;

import com.naocraftlab.skins.server.plugin.common.ServerRuntimeIdentity;
import org.bukkit.Bukkit;

import java.lang.reflect.Modifier;
import java.util.Locale;
import java.util.function.Consumer;


final class BukkitRuntimeDetector {
    static void verifyRegionSchedulerAbi(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> player = Class.forName("org.bukkit.entity.Player", false, loader);
        Class<?> plugin = Class.forName("org.bukkit.plugin.Plugin", false, loader);
        Class<?> scheduler = Class.forName("io.papermc.paper.threadedregions.scheduler.EntityScheduler", false, loader);
        Class<?> task = Class.forName("io.papermc.paper.threadedregions.scheduler.ScheduledTask", false, loader);
        requireInstanceMethod(player, "getScheduler", scheduler);
        requireInstanceMethod(scheduler, "run", task, plugin, Consumer.class, Runnable.class);
        requireInstanceMethod(scheduler, "runDelayed", task, plugin, Consumer.class, Runnable.class, long.class);
    }

    private static void requireInstanceMethod(Class<?> type, String name, Class<?> returns, Class<?>... parameters)
            throws ReflectiveOperationException {
        var method = type.getMethod(name, parameters);
        if (Modifier.isStatic(method.getModifiers()) || method.getReturnType() != returns) {
            throw new NoSuchMethodException(type.getName() + "#" + name);
        }
    }
    private BukkitRuntimeDetector() {
    }

    static Detection detect() {
        return detect(Bukkit.getName(), Bukkit.getBukkitVersion(),
                classPresent("io.papermc.paper.threadedregions.RegionizedServer"),
                classPresent("io.papermc.paper.configuration.GlobalConfiguration"));
    }

    static Detection detect(String name, String bukkitVersion, boolean regionized, boolean paperConfiguration) {
        String normalized = name.toLowerCase(Locale.ROOT);
        ServerRuntimeIdentity.Family family = switch (normalized) {
            case "canvas" -> ServerRuntimeIdentity.Family.CANVAS;
            case "folia" -> ServerRuntimeIdentity.Family.FOLIA;
            case "paper" -> ServerRuntimeIdentity.Family.PAPER;
            case "purpur" -> ServerRuntimeIdentity.Family.PURPUR;
            case "spigot" -> ServerRuntimeIdentity.Family.SPIGOT;
            case "craftbukkit" -> ServerRuntimeIdentity.Family.CRAFTBUKKIT;
            default -> null;
        };
        if (family == null) {
            return Detection.unsupported("unknown Bukkit-family runtime " + name);
        }
        if (family == ServerRuntimeIdentity.Family.CANVAS && (!regionized || !paperConfiguration)) {
            return Detection.unsupported("Canvas runtime topology mismatch");
        }
        ServerRuntimeIdentity.ThreadingModel threading =
                regionized
                        ? ServerRuntimeIdentity.ThreadingModel.REGIONIZED
                        : ServerRuntimeIdentity.ThreadingModel.CLASSIC;
        String minecraftVersion = minecraftVersion(bukkitVersion);
        try {
            return Detection.supported(new ServerRuntimeIdentity(
                    minecraftVersion, family, threading));
        } catch (IllegalArgumentException invalidVersion) {
            return Detection.unsupported("unsupported Minecraft version "
                    + minecraftVersion);
        }
    }

    static String minecraftVersion(String bukkitVersion) {
        int qualifier = bukkitVersion.indexOf('-');
        int paperBuild = bukkitVersion.indexOf(".build.");
        int end = bukkitVersion.length();
        if (qualifier >= 0) {
            end = Math.min(end, qualifier);
        }
        if (paperBuild >= 0) {
            end = Math.min(end, paperBuild);
        }
        return bukkitVersion.substring(0, end);
    }

    private static boolean classPresent(String name) {
        try {
            Class.forName(name, false, BukkitRuntimeDetector.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError absent) {
            return false;
        }
    }

    record Detection(ServerRuntimeIdentity identity, String diagnostic) {
        static Detection supported(ServerRuntimeIdentity identity) {
            return new Detection(identity, "");
        }

        static Detection unsupported(String diagnostic) {
            return new Detection(null, diagnostic);
        }

        boolean supported() {
            return identity != null;
        }
    }
}
