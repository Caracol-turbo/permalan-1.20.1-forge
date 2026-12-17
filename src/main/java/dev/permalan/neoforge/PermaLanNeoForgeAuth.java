package dev.permalan.neoforge;

import dev.permalan.PermaLan;

import com.mojang.authlib.GameProfile;
import dev.permalan.auth.AuthAnswerPayload;
import dev.permalan.auth.AuthChallengePayload;
import dev.permalan.auth.AuthClient;
import dev.permalan.auth.AuthHost;
import dev.permalan.client.SkinCache;
import dev.permalan.skins.SkinPayload;
import java.util.function.Consumer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ConfigurationTask;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.network.configuration.ICustomConfigurationTask;
import net.neoforged.neoforge.network.event.RegisterConfigurationTasksEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

/** Player-password check during the configuration phase (see AUTH_NET_SPEC.md). */
final class PermaLanNeoForgeAuth {
    private PermaLanNeoForgeAuth() {}

    private record AuthTask(AuthChallengePayload challenge) implements ICustomConfigurationTask {
        static final ConfigurationTask.Type TYPE = new ConfigurationTask.Type("permalan:auth");

        @Override
        public void run(Consumer<CustomPacketPayload> sender) {
            sender.accept(challenge);
        }

        @Override
        public ConfigurationTask.Type type() {
            return TYPE;
        }
    }

    static void register(IEventBus modBus) {
        modBus.addListener(PermaLanNeoForgeAuth::onRegisterPayloads);
        modBus.addListener(PermaLanNeoForgeAuth::onRegisterTasks);
    }

    private static void onRegisterPayloads(RegisterPayloadHandlersEvent event) {
        event.registrar(PermaLan.MOD_ID).optional()
            .configurationToClient(AuthChallengePayload.TYPE, AuthChallengePayload.STREAM_CODEC, PermaLanNeoForgeAuth::onChallenge)
            .configurationToServer(AuthAnswerPayload.TYPE, AuthAnswerPayload.STREAM_CODEC, PermaLanNeoForgeAuth::onAnswer)
            .playToClient(SkinPayload.TYPE, SkinPayload.STREAM_CODEC, (p, ctx) -> SkinCache.INSTANCE.apply(p))
            .playToClient(dev.permalan.join.WorldInfoPayload.TYPE, dev.permalan.join.WorldInfoPayload.STREAM_CODEC, (p, ctx) -> dev.permalan.client.GuestLink.onWorldInfo(p));
    }

    private static void onRegisterTasks(RegisterConfigurationTasksEvent event) {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null || !(event.getListener() instanceof ServerCommonPacketListenerImpl listener)) return;
        GameProfile profile = listener.getOwner();
        AuthChallengePayload challenge = AuthHost.INSTANCE.challengeFor(server, profile, server.isSingleplayerOwner(dev.permalan.compat.Compat.keyOf(profile)));
        if (challenge == null) return;
        if (!event.getListener().hasChannel(AuthChallengePayload.TYPE)) {
            event.getListener().disconnect(Component.literal(Component.translatable("permalan.auth.required").getString())); // resolved here: the client has no PermaLAN lang file
            return;
        }
        event.register(new AuthTask(challenge));
    }

    private static void onAnswer(AuthAnswerPayload answer, IPayloadContext context) {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null || !(context.listener() instanceof ServerCommonPacketListenerImpl listener)) return;
        Component reason = AuthHost.INSTANCE.onAnswer(server, listener.getOwner(), answer);
        if (reason == null) {
            context.finishCurrentTask(AuthTask.TYPE);
        } else {
            context.disconnect(reason);
        }
    }

    private static void onChallenge(AuthChallengePayload challenge, IPayloadContext context) {
        AuthClient.INSTANCE.onChallenge(challenge, answer -> {
            context.reply(answer);
            return kotlin.Unit.INSTANCE;
        });
    }
}
