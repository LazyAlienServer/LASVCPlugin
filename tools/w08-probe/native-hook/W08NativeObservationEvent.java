// THROWAWAY W08-E notification: native auth outcome and closure remain separate facts.
package com.velocitypowered.api.event.connection;

import com.velocitypowered.api.proxy.W08NativeSnapshot;

public record W08NativeObservationEvent(String kind, W08NativeSnapshot snapshot, String closeCause) { }
