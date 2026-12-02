package com.trianova.catalog.web.common;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Traduce la versión de bloqueo optimista a HTTP y de vuelta.
 *
 * Toda respuesta con un único recurso lleva su versión en el header ETag ("3").
 * Una actualización completa (PUT) debe devolverla en If-Match: así el servidor sabe
 * sobre qué versión calculó el cliente su cambio.
 */
public final class ETags {

    /** Versión entre comillas, como exige RFC 9110. Se acepta el prefijo débil W/. */
    private static final Pattern VERSION = Pattern.compile("^(?:W/)?\"(\\d+)\"$");

    private ETags() {
    }

    public static <T> ResponseEntity<T> ok(T body, Long version) {
        return withETag(HttpStatus.OK, body, version);
    }

    public static <T> ResponseEntity<T> created(T body, Long version) {
        return withETag(HttpStatus.CREATED, body, version);
    }

    /**
     * Versión enviada en If-Match. Sin header: 428, porque sin él un PUT podría pisar
     * un cambio ajeno. Con un valor que no es una versión (incluido "*"): 400.
     */
    public static long requiredVersion(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new PreconditionRequiredException();
        }
        Matcher matcher = VERSION.matcher(ifMatch.trim());
        if (!matcher.matches()) {
            throw new IllegalArgumentException(
                    "If-Match must be the ETag returned for the resource, for example \"3\"");
        }
        return Long.parseLong(matcher.group(1));
    }

    private static <T> ResponseEntity<T> withETag(HttpStatus status, T body, Long version) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
        if (version != null) {
            builder.eTag("\"" + version + "\"");
        }
        return builder.body(body);
    }
}
