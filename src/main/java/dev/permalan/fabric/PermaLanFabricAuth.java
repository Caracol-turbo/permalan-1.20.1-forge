package dev.permalan.fabric;

import dev.permalan.PermaLan;

import dev.permalan.auth.AuthAnswerPayload;
import dev.permalan.auth.AuthChallengePayload;
import dev.permalan.auth.AuthClient;
import dev.permalan.auth.AuthHost;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.network.ConfigurationTask;

/** Player-password check during the configuration phase (see AUTH_NET_SPEC.md). */
final class PermaLanFabricAuth {
    private PermaLanFabricAuth() {}

    private record AuthTask(AuthChallengePayload challenge) implements ConfigurationTask {
        static final ConfigurationTask.Type TYPE = new ConfigurationTask.Type("permalan:auth");

        @Override
        public void start(Consumer<Packet<?>> sender) {
            sender.accept(new ClientboundCustomPayloadPacket(challenge));
        }

        @Override
        public ConfigurationTask.Type type() {
            return TYPE;
        }
    }

    static void register() {
        PayloadTypeRegistry.configurationS2C().register(AuthChallengePayload.TYPE, AuthChallengePayload.STREAM_CODEC);
        PayloadTypeRegistry.configurationC2S().register(AuthAnswerPayload.TYPE, AuthAnswerPayload.STREAM_CODEC);

        ServerConfigurationConnectionEvents.CONFIGURE.register((handler, server) -> {
            var profile = handler.getOwner();
            AuthChallengePayload challenge = AuthHost.INSTANCE.challengeFor(server, profile, server.isSingleplayerOwner(dev.permalan.compat.Compat.keyOf(profile)));
            if (challenge == null) return;
            if (!ServerConfigurationNetworking.canSend(handler, AuthChallengePayload.TYPE)) {
                handler.disconnect(Component.literal(Component.translatable("permalan.auth.required").getString())); // resolved here: the client has no PermaLAN lang file
                return;
            }
            handler.addTask(new AuthTask(challenge));
        });

        ServerConfigurationNetworking.registerGlobalReceiver(AuthAnswerPayload.TYPE, (answer, context) -> {
            var handler = context.networkHandler();
            Component reason = AuthHost.INSTANCE.onAnswer(context.server(), handler.getOwner(), answer);
            if (reason == null) {
                handler.completeTask(AuthTask.TYPE);
            } else {
                handler.disconnect(reason);
            }
        });

        ClientConfigurationNetworking.registerGlobalReceiver(AuthChallengePayload.TYPE, (challenge, context) ->
            AuthClient.INSTANCE.onChallenge(challenge, answer -> {
                context.responseSender().sendPacket(answer);
                return kotlin.Unit.INSTANCE;
            }));
    }
}
