package com.velocitypowered.proxy.connection.client;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.protocol.netty.MinecraftDecoder;
import com.velocitypowered.proxy.protocol.netty.MinecraftVarintFrameDecoder;
import com.velocitypowered.proxy.protocol.packet.ServerLoginPacket;
import io.netty.channel.ChannelInboundHandler;
import io.netty.handler.timeout.ReadTimeoutHandler;
import io.netty.util.AttributeKey;
import java.util.UUID;

/** Evidence for the pinned direct receiver only; never a claim about a forwarding hop. */
public record OriginalLogin(int protocol, String username, UUID declaredUuid) {
  private static final AttributeKey<ProtocolVersion> HANDSHAKE = AttributeKey.newInstance("las-original-handshake");
  private static final AttributeKey<OriginalLogin> LOGIN = AttributeKey.newInstance("las-original-login");

  static void handshake(MinecraftConnection connection, ProtocolVersion protocol) {
    if (directPipeline(connection)) connection.getChannel().attr(HANDSHAKE).setIfAbsent(protocol);
  }

  static boolean login(MinecraftConnection connection, ServerLoginPacket packet) {
    if (!directPipeline(connection)) return false;
    ProtocolVersion protocol = connection.getChannel().attr(HANDSHAKE).getAndSet(null);
    if (protocol == null || protocol != connection.getProtocolVersion()) return false;
    UUID uuid = packet.getHolderUuid();
    // Pinned decoder: before 1.19.1 there is no field, 1.19.1–1.20.1 is optional,
    // and 1.20.2+ requires a complete UUID. A present all-zero UUID is still CLIENT.
    if ((protocol.lessThan(ProtocolVersion.MINECRAFT_1_19_1) && uuid != null)
        || (protocol.noLessThan(ProtocolVersion.MINECRAFT_1_20_2) && uuid == null)) return false;
    return connection.getChannel().attr(LOGIN)
        .setIfAbsent(new OriginalLogin(protocol.getProtocol(), packet.getUsername(), uuid)) == null;
  }

  public static OriginalLogin consume(MinecraftConnection connection) {
    return directPipeline(connection) ? connection.getChannel().attr(LOGIN).getAndSet(null) : null;
  }

  private static boolean directPipeline(MinecraftConnection connection) {
    if (!connection.eventLoop().inEventLoop() || connection.isClosed()) return false;
    int index = 0;
    for (var entry : connection.getChannel().pipeline()) {
      var handler = entry.getValue();
      if (!(handler instanceof ChannelInboundHandler)) continue;
      boolean nativeHandler = switch (index++) {
        case 0 -> handler.getClass() == MinecraftVarintFrameDecoder.class;
        case 1 -> handler.getClass() == ReadTimeoutHandler.class;
        case 2 -> handler.getClass() == MinecraftDecoder.class;
        case 3 -> handler == connection && handler.getClass() == MinecraftConnection.class;
        default -> false;
      };
      if (!nativeHandler) return false;
    }
    return index == 4;
  }
}
