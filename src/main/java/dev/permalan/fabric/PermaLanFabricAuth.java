package dev.permalan.fabric;

//? if >=1.20.5 {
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

// Player-password check during the configuration phase (see AUTH_NET_SPEC.md).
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
//?} else {
/*
import dev.permalan.auth.AuthAnswerPayload;
import dev.permalan.auth.AuthChallengePayload;
import dev.permalan.auth.AuthClient;
import dev.permalan.auth.AuthHost;
import com.mojang.authlib.GameProfile;
import java.lang.reflect.Field;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.networking.v1.ClientLoginNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerLoginConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerLoginNetworking;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;

// Player-password check before 1.20.5: there is no configuration phase with custom payloads, so the
// challenge is a login query and the guest's answer is its response (login waits for it).
final class PermaLanFabricAuth {
    private PermaLanFabricAuth() {}

    private static Field profileField;

    // The connecting player's profile; the login listener has no public getter for it.
    private static GameProfile profileOf(ServerLoginPacketListenerImpl handler) {
        try {
            if (profileField == null) {
                for (Field f : ServerLoginPacketListenerImpl.class.getDeclaredFields()) {
                    if (f.getType() == GameProfile.class) {
                        f.setAccessible(true);
                        profileField = f;
                        break;
                    }
                }
            }
            return profileField == null ? null : (GameProfile) profileField.get(handler);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    static void register() {
        ServerLoginConnectionEvents.QUERY_START.register((handler, server, sender, synchronizer) -> {
            GameProfile profile = profileOf(handler);
            if (profile == null) return;
            AuthChallengePayload challenge = AuthHost.INSTANCE.challengeFor(server, profile, server.isSingleplayerOwner(profile));
            if (challenge == null) return;
            FriendlyByteBuf buf = PacketByteBufs.create();
            AuthChallengePayload.write(buf, challenge);
            sender.sendPacket(AuthChallengePayload.ID, buf);
        });

        ServerLoginNetworking.registerGlobalReceiver(AuthChallengePayload.ID, (server, handler, understood, buf, synchronizer, responseSender) -> {
            if (!understood) {
                // Resolved here: the client has no PermaLAN lang file.
                handler.disconnect(Component.literal(Component.translatable("permalan.auth.required").getString()));
                return;
            }
            AuthAnswerPayload answer = AuthAnswerPayload.read(buf);
            GameProfile profile = profileOf(handler);
            Component reason = profile == null ? Component.translatable("permalan.auth.required") : AuthHost.INSTANCE.onAnswer(server, profile, answer);
            if (reason != null) handler.disconnect(reason);
        });

        ClientLoginNetworking.registerGlobalReceiver(AuthChallengePayload.ID, (client, handler, buf, listenerAdder) -> {
            AuthChallengePayload challenge = AuthChallengePayload.read(buf);
            CompletableFuture<FriendlyByteBuf> response = new CompletableFuture<>();
            AuthClient.INSTANCE.onChallenge(challenge, answer -> {
                FriendlyByteBuf out = PacketByteBufs.create();
                AuthAnswerPayload.write(out, answer);
                response.complete(out);
                return kotlin.Unit.INSTANCE;
            });
            return response;
        });
    }
}
*///?}
