package io.github.mirotol.carebridge.messaging;

/** A message cannot be processed again in its present state. The text is meant for the person who asked. */
public class RestartRefusedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public RestartRefusedException(String message) {
        super(message);
    }
}
