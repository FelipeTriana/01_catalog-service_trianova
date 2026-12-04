package com.trianova.catalog.r2dbc;

import com.trianova.catalog.domain.common.ex.BusinessException;
import io.r2dbc.spi.R2dbcException;
import reactor.core.publisher.Mono;

/**
 * Traduce el vencimiento de lockWaitTimeout a RESOURCE_BUSY en toda sentencia que puede
 * esperar un lock (bitácora, entrada 31). Se mira el SQLSTATE porque Spring envuelve este
 * error en una excepción genérica que también usa para fallos de conexión, y esos no deben
 * disfrazarse de recurso ocupado.
 */
public final class LockTimeouts {

    private static final String LOCK_NOT_AVAILABLE = "55P03";

    private LockTimeouts() {
    }

    public static <T> Mono<T> asResourceBusy(Mono<T> statement) {
        return statement.onErrorMap(LockTimeouts::isLockTimeout,
                e -> BusinessException.Type.RESOURCE_BUSY.build());
    }

    private static boolean isLockTimeout(Throwable error) {
        return error.getCause() instanceof R2dbcException cause && LOCK_NOT_AVAILABLE.equals(cause.getSqlState());
    }
}
