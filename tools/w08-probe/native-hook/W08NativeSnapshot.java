// THROWAWAY W08-E API vocabulary; not an upstream-supported Velocity API.
package com.velocitypowered.api.proxy;

import java.util.UUID;

public record W08NativeSnapshot(UUID handle, long sequence, String outcome,
                                UUID originalUuid, String originalName, boolean online, boolean closed) { }
