// THROWAWAY W08-K API: declared local processing only, never remote/business authority.
package com.velocitypowered.api.proxy;

import com.velocitypowered.api.event.connection.W08NativeObservationEvent;
import java.util.concurrent.CompletionStage;

@FunctionalInterface
public interface W08RequiredConsumer {
    CompletionStage<W08NativeReceipt> accept(W08NativeObservationEvent event);
}
