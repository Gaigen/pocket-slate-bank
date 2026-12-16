package com.gaigen.slatebank;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

public final class BankPackets {
    private BankPackets() {}

    public record Request(String json) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(BankMod.id("request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of(
                (buffer, request) -> buffer.writeUtf(request.json, 4096), buffer -> new Request(buffer.readUtf(4096)));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record View(String json) implements CustomPacketPayload {
        public static final Type<View> TYPE = new Type<>(BankMod.id("view"));
        public static final StreamCodec<RegistryFriendlyByteBuf, View> CODEC = StreamCodec.of(
                (buffer, response) -> buffer.writeUtf(response.json, 130_000), buffer -> new View(buffer.readUtf(130_000)));

        @Override public Type<View> type() { return TYPE; }
    }
}
