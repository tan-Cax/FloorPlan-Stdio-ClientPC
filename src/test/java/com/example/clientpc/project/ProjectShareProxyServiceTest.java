package com.example.clientpc.project;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ProjectShareProxyServiceTest {

    private ProjectRepository projects;
    private MockRestServiceServer server;
    private ProjectShareProxyService service;

    @BeforeEach
    void setUp() {
        projects = mock(ProjectRepository.class);
        when(projects.findById("p1")).thenReturn(Optional.of(new Project(
                "p1", "我的家", 1L, 2L, "original.png", "plan.png", "image/png",
                800, 600, "thumbnail.png", null, null, null, null, null, null, null,
                "{}", 1
        )));
        RestClient.Builder builder = RestClient.builder().baseUrl("http://service.test");
        server = MockRestServiceServer.bindTo(builder).build();
        service = new ProjectShareProxyService(projects, builder.build(), new ObjectMapper(), "http://localhost:8080/");
    }

    @Test
    void createShareProxiesByClientProjectIdAndEnrichesShareUrl() {
        server.expect(requestTo("http://service.test/api/projects/by-client/p1/share"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Cookie", "FPS_SESSION=token"))
                .andExpect(content().string(containsString("168")))
                .andRespond(withSuccess("""
                        {
                          "success": true,
                          "message": "ok",
                          "data": {
                            "token": "tok_abc",
                            "sharePath": "/share/tok_abc",
                            "expiresAt": 999000,
                            "createdAt": 100,
                            "expiresInHours": 168
                          }
                        }
                        """, MediaType.APPLICATION_JSON));

        JsonNode result = service.createShare("p1", "token", Map.of("expiresInHours", 168));

        assertThat(result.path("token").asText()).isEqualTo("tok_abc");
        assertThat(result.path("shareUrl").asText()).isEqualTo("http://localhost:8080/share/tok_abc");
        assertThat(result.path("expiresAt").asLong()).isEqualTo(999000L);
        server.verify();
    }

    @Test
    void memberOperationsForwardCookieAndPayload() {
        server.expect(requestTo("http://service.test/api/projects/by-client/p1/members"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Cookie", "FPS_SESSION=token"))
                .andExpect(content().string(containsString("bob@example.com")))
                .andRespond(withSuccess("""
                        {"success":true,"message":"ok","data":{"userId":2,"email":"bob@example.com","nickname":"Bob","role":"EDITOR","createdAt":1}}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://service.test/api/projects/by-client/p1/members/2"))
                .andExpect(method(HttpMethod.DELETE))
                .andExpect(header("Cookie", "FPS_SESSION=token"))
                .andRespond(withSuccess("""
                        {"success":true,"message":"ok","data":null}
                        """, MediaType.APPLICATION_JSON));

        JsonNode added = service.addMember("p1", "token", Map.of("email", "bob@example.com", "role", "EDITOR"));
        assertThat(added.path("userId").asInt()).isEqualTo(2);
        service.removeMember("p1", "token", 2L);
        server.verify();
    }
}
