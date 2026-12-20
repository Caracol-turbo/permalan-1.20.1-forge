package dev.permalan.forge;

import dev.permalan.PermaLan;

import com.mojang.authlib.GameProfile;
import dev.permalan.auth.AuthAnswerPayload;
import dev.permalan.auth.AuthChallengePayload;
import dev.permalan.auth.AuthClient;
import dev.permalan.auth.AuthHost;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;

/**
 * Player-password check. Forge 1.20.1 has no configuration phase and no login query API, so the
 * challenge travels as a play-phase payload right after the guest logs in: their client shows the
 * password screen (AuthClient) and answers; without a valid answer the server kicks them, also on
 * timeout. Same semantics as the configuration-phase check on newer versions (see AUTH_NET_SPEC.md).
 */
final class PermaLanForgeAuth {
    private PermaLanForgeAuth() {}

    private static final long TIMEOUT_MILLIS = 60_000;

    /** Guests that got a challenge and have not answered (or been kicked) yet. */
    private static final Set<UUID> PENDING = ConcurrentHashMap.newKeySet();

    private static final ScheduledExecutorService TIMEOUTS =
        Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "PermaLAN-Auth-Timeout");
            thread.setDaemon(true);
            return thread;
        });

    static void register() {
        PermaLanForgeNet.register();
        MinecraftForge.EVENT_BUS.addListener(PermaLanForgeAuth::onPlayerLoggedIn);
        MinecraftForge.EVENT_BUS.addListener(PermaLanForgeAuth::onPlayerLoggedOut);
    }

    private static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        ServerPlayer player = (ServerPlayer) event.getEntity();
        MinecraftServer server = player.getServer();
        if (server == null) return;
        GameProfile profile = player.getGameProfile();
        // The host's own memory connection is never challenged (challengeFor returns null for it).
        AuthChallengePayload challenge = AuthHost.INSTANCE.challengeFor(server, profile, server.isSingleplayerOwner(profile));
        if (challenge == null) return;
        PermaLanForgeNet.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), challenge);
        UUID uuid = player.getUUID();
        PENDING.add(uuid);
        TIMEOUTS.schedule(() -> {
            if (!PENDING.remove(uuid)) return;
            server.execute(() -> {
                ServerPlayer pending = server.getPlayerList().getPlayer(uuid);
                if (pending != null) {
                    // Resolved here: same message the other loaders send, in the host's language.
                    pending.connection.disconnect(Component.literal(Component.translatable("permalan.auth.required").getString()));
                }
            });
        }, TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
    }

    private static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        PENDING.remove(event.getEntity().getUUID());
    }

    /** S2C: the guest's client answers with the password screen (AuthClient). */
    static void onChallenge(AuthChallengePayload challenge, Supplier<NetworkEvent.Context> context) {
        context.get().setPacketHandled(true);
        Minecraft.getInstance().execute(() -> AuthClient.INSTANCE.onChallenge(challenge, answer -> {
            Minecraft.getInstance().execute(() -> PermaLanForgeNet.CHANNEL.sendToServer(answer));
            return kotlin.Unit.INSTANCE;
        }));
    }

    /** C2S: check the answer; kick on failure. */
    static void onAnswer(AuthAnswerPayload answer, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        ServerPlayer sender = context.getSender();
        context.enqueueWork(() -> {
            try {
                if (sender == null) return;
                PENDING.remove(sender.getUUID());
                MinecraftServer server = sender.getServer();
                if (server == null) return;
                Component reason = AuthHost.INSTANCE.onAnswer(server, sender.getGameProfile(), answer);
                if (reason != null) sender.connection.disconnect(reason);
            } finally {
                context.setPacketHandled(true);
            }
        });
    }
}