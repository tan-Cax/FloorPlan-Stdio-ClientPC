package com.example.clientpc.business;

import com.example.clientpc.api.auth.ProxyResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

class AuthProxyServiceTest {

    private MockRestServiceServer server;
    private AuthProxyService service;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://service.test");
        server = MockRestServiceServer.bindTo(builder).build();
        service = new AuthProxyService(builder.build());
    }

    @Test
    void registerForwardsBodyAndCookieAndReturnsSetCookies() {
        String body = "{\"email\":\"alice@example.com\",\"password\":\"password123\"}";
        server.expect(requestTo("http://service.test/api/auth/register"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.COOKIE, "FPS_SESSION=old"))
                .andExpect(header(HttpHeaders.CONTENT_TYPE, containsString("application/json")))
                .andExpect(content().string(body))
                .andRespond(withStatus(HttpStatus.CREATED)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.SET_COOKIE, "FPS_SESSION=new; Path=/; HttpOnly")
                        .body("{\"success\":true,\"message\":\"注册成功\"}"));

        ProxyResult result = service.register(body, "FPS_SESSION=old");

        assertThat(result.status()).isEqualTo(201);
        assertThat(result.setCookies()).containsExactly("FPS_SESSION=new; Path=/; HttpOnly");
        assertThat(result.body()).contains("\"success\":true");
        server.verify();
    }

    @Test
    void loginDoesNotSendCookieHeaderWhenCookieIsBlank() {
        String body = "{\"email\":\"alice@example.com\",\"password\":\"password123\"}";
        server.expect(requestTo("http://service.test/api/auth/login"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(headerDoesNotExist(HttpHeaders.COOKIE))
                .andExpect(content().string(body))
                .andRespond(withStatus(HttpStatus.OK)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"success\":true}"));

        ProxyResult result = service.login(body, "   ");

        assertThat(result.status()).isEqualTo(200);
        assertThat(result.body()).isEqualTo("{\"success\":true}");
        server.verify();
    }

    @Test
    void meForwardsGetRequestAndCookie() {
        server.expect(requestTo("http://service.test/api/auth/me"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.COOKIE, "FPS_SESSION=token"))
                .andRespond(withStatus(HttpStatus.OK)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"success\":true,\"data\":{\"id\":1}}"));

        ProxyResult result = service.me("FPS_SESSION=token");

        assertThat(result.status()).isEqualTo(200);
        assertThat(result.setCookies()).isEmpty();
        assertThat(result.body()).contains("\"id\":1");
        server.verify();
    }

    @Test
    void logoutForwardsPostWithoutBody() {
        server.expect(requestTo("http://service.test/api/auth/logout"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.COOKIE, "FPS_SESSION=token"))
                .andRespond(withStatus(HttpStatus.OK)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.SET_COOKIE, "FPS_SESSION=; Max-Age=0")
                        .body("{\"success\":true}"));

        ProxyResult result = service.logout("FPS_SESSION=token");

        assertThat(result.status()).isEqualTo(200);
        assertThat(result.setCookies()).containsExactly("FPS_SESSION=; Max-Age=0");
        server.verify();
    }

    @Test
    void propagatesErrorStatusBodyAndMultipleCookies() {
        server.expect(requestTo("http://service.test/api/auth/login"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.SET_COOKIE, "a=1", "b=2")
                        .body("{\"success\":false,\"message\":\"邮箱或密码错误\"}"));

        ProxyResult result = service.login("{}", null);

        assertThat(result.status()).isEqualTo(401);
        assertThat(result.setCookies()).containsExactly("a=1", "b=2");
        assertThat(result.body()).contains("邮箱或密码错误");
    }
}
