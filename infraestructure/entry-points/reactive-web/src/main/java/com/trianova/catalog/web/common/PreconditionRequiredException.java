package com.trianova.catalog.web.common;

/**
 * Falta el header If-Match en una operación que lo exige. Es una regla del protocolo
 * HTTP, no del negocio, por eso vive en el adaptador web y no en BusinessException.
 */
public class PreconditionRequiredException extends RuntimeException {

    public PreconditionRequiredException() {
        super("This request requires the If-Match header with the resource ETag");
    }
}
