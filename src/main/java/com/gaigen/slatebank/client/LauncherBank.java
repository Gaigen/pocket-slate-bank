package com.gaigen.slatebank.client;

import com.gaigen.slatebank.BankGameplay;
import com.gaigen.slatebank.BankPackets;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Predicate;
import java.util.stream.Stream;

public final class LauncherBank {
    private static final String OPEN_MODULE = "changed(\"module.open\", { app: apps[view].addon }).catch(reportFailure);";
    private static final Gson JSON = new Gson();
    private static final String CLOSED = "{\"error\":\"Bank was closed.\"}";
    private static final Map<UUID, Pending> pending = new LinkedHashMap<>();
    private static Screen owner;

    private LauncherBank() {}

    public interface Surface {
        void slateBank$send(String event, JsonElement value);
    }

    private record Pending(long expires, CompletableFuture<String> answer) {}

    public static CharSequence extendPage(CharSequence original) {
        String html = original.toString();
        int body = html.lastIndexOf("</body>");
        if (body < 0 || !html.contains(OPEN_MODULE) || Resources.HTML.isEmpty()) return original;
        // Keep the original open call intact so other installed add-ons can attach their own app.
        return (html.substring(0, body) + Resources.HTML + html.substring(body)).replace(OPEN_MODULE,
                "if (!window.dispatchEvent(new CustomEvent('slate-bank-open', {cancelable:true, detail:apps[view].addon}))) return;\n      " + OPEN_MODULE);
    }

    static void tick(Minecraft client) {
        if (owner != null && client.screen != owner) close();
        long now = System.nanoTime();
        var iterator = pending.values().iterator();
        while (iterator.hasNext()) {
            var call = iterator.next();
            if (call.expires > now) continue;
            iterator.remove();
            call.answer.complete("{\"error\":\"The server did not reply. Retry the same action.\"}");
        }
    }

    static boolean allowKey(Screen screen, int key) {
        if (key != GLFW.GLFW_KEY_ESCAPE || owner != screen) return true;
        ((Surface) owner).slateBank$send("slate-bank-back", new JsonObject());
        return false;
    }

    private static void close() {
        owner = null;
        for (var call : pending.values()) call.answer.complete(CLOSED);
        pending.clear();
    }

    public static CompletionStage<String> query(String message, Predicate<Screen> ownsScreen) {
        var client = Minecraft.getInstance();
        return client.submit(() -> {
            var screen = client.screen;
            if (!(screen instanceof Surface) || !ownsScreen.test(screen)) return completed(CLOSED);
            try {
                var input = JsonParser.parseString(message).getAsJsonObject();
                var op = input.get("op").getAsString();
                if (op.equals("open")) {
                    if (owner != screen) close();
                    owner = screen;
                    return completed("{\"open\":true}");
                }
                if (owner != screen) return completed(CLOSED);
                if (op.equals("close")) {
                    close();
                    return completed("{}");
                }
                if (op.equals("copy")) {
                    var value = input.get("number").getAsString();
                    if (!value.matches("[0-9 ]{12,14}")) return completed("{}");
                    client.keyboardHandler.setClipboard(value);
                    return completed("{\"copied\":true}");
                }
                if (op.equals("catalog")) return completed(catalog(input).toString());
                input.remove("action");
                var id = input.has("call") ? UUID.fromString(input.get("call").getAsString()) : UUID.randomUUID();
                input.addProperty("call", id.toString());
                if (pending.size() >= 12 || pending.containsKey(id)) return completed("{\"error\":\"Bank is busy. Try again.\"}");
                if (!BankClientPlatform.send(new BankPackets.Request(input.toString()))) {
                    return completed("{\"error\":\"This server does not have Pocket Slate Bank.\"}");
                }
                var answer = new CompletableFuture<String>();
                pending.put(id, new Pending(System.nanoTime() + 6_000_000_000L, answer));
                return answer;
            } catch (RuntimeException invalid) {
                return completed("{\"error\":\"Invalid Bank request.\"}");
            }
        }).thenCompose(stage -> stage);
    }

    static void receive(BankPackets.View packet) {
        Minecraft.getInstance().execute(() -> {
            try {
                var reply = JsonParser.parseString(packet.json()).getAsJsonObject();
                var key = UUID.fromString(reply.get("call").getAsString());
                var call = pending.remove(key);
                if (call != null) call.answer.complete(packet.json());
            } catch (RuntimeException invalid) {
                LoggerFactory.getLogger("slate-bank").debug("Invalid bank response", invalid);
            }
        });
    }

    private static CompletableFuture<String> completed(String result) {
        return CompletableFuture.completedFuture(result);
    }

    private record CatalogEntry(String id, String name, String mod) {}

    private static JsonObject catalog(JsonObject input) {
        var words = input.get("search").getAsString().toLowerCase(Locale.ROOT).strip().split("\\s+");
        boolean tags = input.get("tags").getAsBoolean();
        Stream<CatalogEntry> entries = switch (input.get("type").getAsString()) {
            case "BLOCK" -> tags
                    ? BuiltInRegistries.BLOCK.getTagNames().map(tag -> new CatalogEntry("#" + tag.location(),
                            tag.location().getPath().replace('_', ' '), tag.location().getNamespace()))
                    : BuiltInRegistries.BLOCK.stream().filter(block -> block != Blocks.AIR && block != Blocks.CAVE_AIR && block != Blocks.VOID_AIR)
                            .map(block -> entry(BuiltInRegistries.BLOCK.getKey(block), block.getName().getString()));
            case "MOB" -> tags
                    ? BuiltInRegistries.ENTITY_TYPE.getTagNames().map(tag -> new CatalogEntry("#" + tag.location(),
                            tag.location().getPath().replace('_', ' '), tag.location().getNamespace()))
                    : BuiltInRegistries.ENTITY_TYPE.stream().filter(BankGameplay::mobType)
                            .map(mob -> entry(BuiltInRegistries.ENTITY_TYPE.getKey(mob), mob.getDescription().getString()));
            default -> BuiltInRegistries.ITEM.stream().filter(item -> item != Items.AIR)
                    .map(item -> entry(BuiltInRegistries.ITEM.getKey(item), new ItemStack(item).getHoverName().getString()));
        };
        var result = new JsonArray();
        entries.filter(entry -> matches(entry, words)).limit(36).forEach(entry -> {
            var row = new JsonObject();
            row.addProperty("id", entry.id);
            row.addProperty("name", entry.name);
            row.addProperty("mod", catalogMod(entry.mod));
            result.add(row);
        });
        var output = new JsonObject();
        output.add("items", result);
        return output;
    }

    private static CatalogEntry entry(net.minecraft.resources.ResourceLocation id, String name) {
        return new CatalogEntry(id.toString(), name, id.getNamespace());
    }

    private static boolean matches(CatalogEntry entry, String[] words) {
        var haystack = (entry.name + " " + entry.id + " " + catalogMod(entry.mod)).toLowerCase(Locale.ROOT);
        for (String word : words) if (!haystack.contains(word)) return false;
        return true;
    }

    private static String catalogMod(String namespace) {
        return switch (namespace) {
            case "minecraft" -> "Minecraft";
            case "c" -> "Common tags";
            default -> BankClientPlatform.modName(namespace);
        };
    }

    private static final class Resources {
        static final String HTML = load();

        private static String load() {
            try {
                var coin = "data:image/png;base64," +
                        Base64.getEncoder().encodeToString(readAsset("textures/gui/coin.png"));
                var style = read("bank.css").replace("/*COIN_TEXTURE*/", coin);
                var app = read("index.html").replace("/*STYLE*/", style).replace("/*SCRIPT*/", read("bank.js"));
                return read("launcher.html").replace("/*BANK_FRAME*/null", JSON.toJson(app));
            } catch (IOException failure) {
                LoggerFactory.getLogger("slate-bank").warn("Could not load the Bank app", failure);
                return "";
            }
        }

        private static String read(String name) throws IOException {
            return new String(readAsset("web/" + name), StandardCharsets.UTF_8);
        }

        private static byte[] readAsset(String name) throws IOException {
            try (var stream = LauncherBank.class.getResourceAsStream("/assets/slate_bank/" + name)) {
                if (stream == null) throw new IOException("Missing " + name);
                return stream.readAllBytes();
            }
        }
    }
}
