package com.example.clientpc.project;

import com.example.clientpc.common.LocalApiException;
import com.example.clientpc.project.dto.PublishedProject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ProjectPublishServiceTest {

    @TempDir
    Path tempDir;

    private ProjectRepository projects;
    private ProjectStorage storage;
    private MockRestServiceServer server;
    private ProjectPublishService service;

    @BeforeEach
    void setUp() {
        projects = mock(ProjectRepository.class);
        storage = new ProjectStorage(tempDir.toString());
        RestClient.Builder builder = RestClient.builder().baseUrl("http://service.test");
        server = MockRestServiceServer.bindTo(builder).build();
        service = new ProjectPublishService(
                projects,
                storage,
                builder.build(),
                new ObjectMapper()
        );
    }

    @Test
    void rejectsWithoutLoginCookie() {
        assertThatThrownBy(() -> service.publish("p1", null))
                .isInstanceOf(LocalApiException.class)
                .satisfies(ex -> assertThat(((LocalApiException) ex).getStatus())
                        .isEqualTo(HttpStatus.UNAUTHORIZED));
    }

    @Test
    void rejectsProjectWithoutPlan() {
        when(projects.findById("p1")).thenReturn(Optional.of(project("p1", null)));

        assertThatThrownBy(() -> service.publish("p1", "token"))
                .isInstanceOf(LocalApiException.class)
                .hasMessage("请先上传户型图再发布");
    }

    @Test
    void publishesPlanAndThumbnail() throws Exception {
        Project project = project("p1", "plan.png");
        when(projects.findById("p1")).thenReturn(Optional.of(project));
        Files.createDirectories(tempDir.resolve("p1"));
        Files.write(tempDir.resolve("p1").resolve("plan.png"), new byte[]{1, 2, 3});
        Files.write(tempDir.resolve("p1").resolve("thumbnail.png"), new byte[]{4, 5, 6});

        server.expect(requestTo("http://service.test/api/projects/sync"))
                .andExpect(method(org.springframework.http.HttpMethod.POST))
                .andExpect(header("Cookie", "FPS_SESSION=token"))
                .andRespond(withSuccess("""
                        {
                          "success": true,
                          "message": "项目已发布",
                          "data": {
                            "id": "remote-1",
                            "clientProjectId": "p1",
                            "name": "我的家",
                            "status": "PUBLISHED",
                            "planUrl": "/api/projects/remote-1/plan",
                            "thumbnailUrl": "/api/projects/remote-1/thumbnail",
                            "finalGlbUrl": null,
                            "planWidth": 800,
                            "planHeight": 600,
                            "revision": 4,
                            "createdAt": 100,
                            "updatedAt": 200,
                            "publishedAt": 200
                          }
                        }
                        """, MediaType.APPLICATION_JSON));

        PublishedProject published = service.publish("p1", "token");

        assertThat(published.id()).isEqualTo("remote-1");
        assertThat(published.name()).isEqualTo("我的家");
        assertThat(published.revision()).isEqualTo(4);
        server.verify();
    }

    private Project project(String id, String planFile) {
        return new Project(
                id,
                "我的家",
                100L,
                200L,
                planFile,
                planFile == null ? null : "plan.png",
                planFile == null ? null : "image/png",
                planFile == null ? null : 800,
                planFile == null ? null : 600,
                planFile == null ? null : "thumbnail.png",
                null, null, null, null, null, null, null,
                "{}",
                4
        );
    }
}
