package dev.permalan.forge;

import dev.permalan.PermaLan;
import dev.permalan.auth.AuthAnswerPayload;
import dev.permalan.auth.AuthChallengePayload;
import dev.permalan.client.GuestLink;
import dev.permalan.client.SkinCache;
import dev.permalan.join.WorldInfoPayload;
import dev.permalan.skins.SkinPayload;
import java.util.Optional;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

/**
 * Forge 1.20.1 has no CustomPacketPayload/StreamCodec and does not route raw custom payload
 * packets to mods, so PermaLAN's payloads travel over a SimpleChannel instead. Both sides run the
 * same mod, so the protocol version is fixed and the channel is registered on client and server.
 */
public final class PermaLanForgeNet {
    private static final String VERSION = "1";

    static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
        dev.permalan.compat.Compat.resourceId(PermaLan.MOD_ID, "main"),
        () -> VERSION,
        VERSION::equals,
        VERSION::equals);

    private PermaLanForgeNet() {}

    static void register() {
        CHANNEL.registerMessage(0, AuthChallengePayload.class,
            (p, buf) -> AuthChallengePayload.write(buf, p),
            AuthChallengePayload::read,
            PermaLanForgeAuth::onChallenge,
            Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(1, AuthAnswerPayload.class,
            (p, buf) -> AuthAnswerPayload.write(buf, p),
            AuthAnswerPayload::read,
            PermaLanForgeAuth::onAnswer,
            Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(2, SkinPayload.class,
            SkinPayload::write,
            SkinPayload::read,
            (p, ctx) -> {
                ctx.get().enqueueWork(() -> SkinCache.INSTANCE.apply(p));
                ctx.get().setPacketHandled(true);
            },
            Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(3, WorldInfoPayload.class,
            WorldInfoPayload::write,
            WorldInfoPayload::read,
            (p, ctx) -> {
                ctx.get().enqueueWork(() -> GuestLink.onWorldInfo(p));
                ctx.get().setPacketHandled(true);
            },
            Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }

    /** Sends one of PermaLAN's S2C play payloads (from Compat.sendCustomPayload). */
    public static void sendToPlayer(ServerPlayer player, ResourceLocation id, Object payload) {
        if (id.equals(SkinPayload.ID)) {
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), (SkinPayload) payload);
        } else if (id.equals(WorldInfoPayload.ID)) {
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), (WorldInfoPayload) payload);
        } else {
            throw new IllegalArgumentException("Unknown PermaLAN payload: " + id);
        }
    }
}