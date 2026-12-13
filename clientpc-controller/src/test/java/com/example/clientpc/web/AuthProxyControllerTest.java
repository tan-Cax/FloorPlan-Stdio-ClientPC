package com.example.clientpc.web;

import com.example.clientpc.api.auth.AuthProxyUseCase;
import com.example.clientpc.api.auth.ProxyResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuthProxyControllerTest {

    private AuthProxyUseCase authProxy;
    private AuthProxyController controller;

    @BeforeEach
    void setUp() {
        authProxy = mock(AuthProxyUseCase.class);
        controller = new AuthProxyController(authProxy);
    }

    @Test
    void registerForwardsBodyAndCookieAndCopiesSetCookieHeaders() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.COOKIE, "FPS_SESSION=old");
        ProxyResult result = new ProxyResult(
                201,
                List.of("FPS_SESSION=new; Path=/; HttpOnly"),
                "{\"success\":true}"
        );
        when(authProxy.register("body", "FPS_SESSION=old")).thenReturn(result);

        ResponseEntity<String> response = controller.register("body", request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getHeaders().get(HttpHeaders.SET_COOKIE))
                .containsExactly("FPS_SESSION=new; Path=/; HttpOnly");
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        assertThat(response.getBody()).isEqualTo("{\"success\":true}");
    }

    @Test
    void loginForwardsRequestWithoutCookieHeader() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        ProxyResult result = new ProxyResult(200, List.of(), "{\"success\":true}");
        when(authProxy.login("body", null)).thenReturn(result);

        ResponseEntity<String> response = controller.login("body", request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().get(HttpHeaders.SET_COOKIE)).isNull();
        assertThat(response.getBody()).isEqualTo("{\"success\":true}");
        verify(authProxy).login("body", null);
    }

    @Test
    void meForwardsCookieAndPreservesErrorStatus() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.COOKIE, "FPS_SESSION=token");
        ProxyResult result = new ProxyResult(
                401,
                List.of(),
                "{\"success\":false,\"message\":\"未登录\"}"
        );
        when(authProxy.me("FPS_SESSION=token")).thenReturn(result);

        ResponseEntity<String> response = controller.me(request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).contains("未登录");
        verify(authProxy).me("FPS_SESSION=token");
    }

    @Test
    void logoutForwardsCookieAndReturnsClearedCookie() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.COOKIE, "FPS_SESSION=token");
        ProxyResult result = new ProxyResult(
                200,
                List.of("FPS_SESSION=; Max-Age=0"),
                "{\"success\":true}"
        );
        when(authProxy.logout("FPS_SESSION=token")).thenReturn(result);

        ResponseEntity<String> response = controller.logout(request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().get(HttpHeaders.SET_COOKIE))
                .containsExactly("FPS_SESSION=; Max-Age=0");
        verify(authProxy).logout("FPS_SESSION=token");
    }
}
