package com.gaigen.slatebank;

import java.lang.reflect.Method;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import org.slf4j.LoggerFactory;

/** Optional connection to the Messenger account directory. */
final class BankMessenger {
    private static final Method DIRECTORY = findDirectory();

    private BankMessenger() {}

    static boolean available() { return DIRECTORY != null; }

    static int number(MinecraftServer server, UUID player) {
        if (DIRECTORY == null) return 0;
        try {
            return (int) DIRECTORY.invoke(null, server, player);
        } catch (ReflectiveOperationException failure) {
            LoggerFactory.getLogger(BankMod.ID).debug("Could not look up the Messenger account", failure);
            return 0;
        }
    }

    private static Method findDirectory() {
        try {
            return Class.forName("com.gaigen.slatemessenger.MessengerDirectory", false, BankMessenger.class.getClassLoader())
                    .getMethod("registeredNumber", MinecraftServer.class, UUID.class);
        } catch (ClassNotFoundException | NoSuchMethodException absent) {
            return null;
        }
    }
}
