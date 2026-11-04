// THROWAWAY W08-K receipt key; no human, credential, connection-registration or target capability.
package com.velocitypowered.api.proxy;

import java.util.Objects;
import java.util.UUID;

public record W08NativeReceipt(UUID handle, long sequence, String kind) {
    public W08NativeReceipt {
        Objects.requireNonNull(handle);
        if (sequence < 1 || !("RESULT".equals(kind) || "CLOSED".equals(kind))) {
            throw new IllegalArgumentException("W08 receipt key required");
        }
    }
}
