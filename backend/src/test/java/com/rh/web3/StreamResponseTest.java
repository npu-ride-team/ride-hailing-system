package com.rh.web3;

import java.io.IOException;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class StreamResponseTest {
    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void disconnectedEventStreamCannotReceiveAnotherBody() throws Exception {
        var response = new MockHttpServletResponse();
        response.setContentType("text/event-stream;charset=UTF-8");
        response.getWriter().write("data: connected\n\n");
        response.flushBuffer();
        assertNull(handler.handleIo(new IOException("client closed"), response));
        assertEquals("data: connected\n\n", response.getContentAsString());
    }

    @Test
    void ioFailureBeforeResponseStillReturnsAnError() {
        var result = handler.handleIo(new IOException("read failed"), new MockHttpServletResponse());
        assertNotNull(result);
        assertEquals(500, result.getStatusCode().value());
        assertNotNull(result.getBody());
    }
}
