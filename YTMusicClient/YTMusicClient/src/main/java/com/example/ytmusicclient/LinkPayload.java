package com.example.ytmusicclient;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Server (YTMusic plugin) theke ashe: player er personal music page er URL. Format: UTF string (varint length + bytes). */
public record LinkPayload(String url) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<LinkPayload> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath("ytmusic", "link"));
    public static final StreamCodec<FriendlyByteBuf, LinkPayload> CODEC =
            CustomPacketPayload.codec(LinkPayload::write, LinkPayload::new);

    public LinkPayload(FriendlyByteBuf buf) {
        this(buf.readUtf());
    }

    public void write(FriendlyByteBuf buf) {
        buf.writeUtf(url);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
