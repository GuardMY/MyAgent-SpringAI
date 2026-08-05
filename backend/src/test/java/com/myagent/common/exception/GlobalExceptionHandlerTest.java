package com.myagent.common.exception;

import org.junit.jupiter.api.Test;
import org.springframework.web.method.annotation.ExceptionHandlerMethodResolver;
import org.springframework.web.util.DisconnectedClientHelper;

import java.io.IOException;
import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class GlobalExceptionHandlerTest {

    @Test
    void resolvesBrokenPipeToTheDedicatedNoContentHandler() {
        Method method = new ExceptionHandlerMethodResolver(GlobalExceptionHandler.class)
                .resolveMethodByExceptionType(IOException.class);

        assertThat(method).isNotNull();
        assertThat(method.getName()).isEqualTo("handleIOException");
        assertThat(method.getReturnType()).isEqualTo(Void.TYPE);
    }

    @Test
    void treatsBrokenPipeAsAClientDisconnect() {
        IOException exception = new IOException("Broken pipe");

        assertThat(DisconnectedClientHelper.isClientDisconnectedException(exception)).isTrue();
        assertThatCode(() -> new GlobalExceptionHandler().handleIOException(exception))
                .doesNotThrowAnyException();
    }
}
