package com.example.clientpc.project;

import com.example.clientpc.project.dto.PublishedProject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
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

class ProjectPublishRenderTest {

    @TempDir
    Path tempDir;

    private ProjectRepository projects;
    private ProjectPublishService service;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() {
        projects = mock(ProjectRepository.class);
        RestClient.Builder builder = RestClient.builder().baseUrl("http://service.test");
        server = MockRestServiceServer.bindTo(builder).build();
        service = new ProjectPublishService(
                projects,
                new ProjectStorage(tempDir.toString()),
                builder.build(),
                new ObjectMapper()
        );
    }

    @Test
    void publishesFinalGlbAndRenderMetadataWhenPresent() throws Exception {
        Project project = project("p1");
        when(projects.findById("p1")).thenReturn(Optional.of(project));
        Path dir = tempDir.resolve("p1");
        Files.createDirectories(dir);
        Files.write(dir.resolve("plan.png"), new byte[]{1, 2, 3});
        Files.write(dir.resolve("thumbnail.png"), new byte[]{4, 5, 6});
        Files.write(dir.resolve("final.glb"), glb(48));
        Files.writeString(dir.resolve("render.meta.json"), """
                {"pascalProjectId":"fps-p1-abc","renderHash":"hash-from-meta","bytes":48,"generatedAt":999000}
                """);

        server.expect(requestTo("http://service.test/api/projects/sync"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Cookie", "FPS_SESSION=token"))
                .andExpect(content().string(containsString("finalGlb")))
                .andExpect(content().string(containsString("renderHash")))
                .andExpect(content().string(containsString("hash-from-meta")))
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
                            "finalGlbUrl": "/api/projects/remote-1/final",
                            "planWidth": 800,
                            "planHeight": 600,
                            "revision": 4,
                            "createdAt": 100,
                            "updatedAt": 200,
                            "publishedAt": 200,
                            "renderHash": "hash-from-meta",
                            "renderUpdatedAt": 999000
                          }
                        }
                        """, MediaType.APPLICATION_JSON));

        PublishedProject published = service.publish("p1", "token");

        assertThat(published.finalGlbUrl()).isEqualTo("/api/projects/remote-1/final");
        assertThat(published.renderHash()).isEqualTo("hash-from-meta");
        assertThat(published.renderUpdatedAt()).isEqualTo(999000L);
        server.verify();
    }

    @Test
    void publishesWithoutRenderFieldsWhenNoGlbExists() throws Exception {
        Project project = project("p2");
        when(projects.findById("p2")).thenReturn(Optional.of(project));
        Path dir = tempDir.resolve("p2");
        Files.createDirectories(dir);
        Files.write(dir.resolve("plan.png"), new byte[]{1, 2, 3});
        Files.write(dir.resolve("thumbnail.png"), new byte[]{4, 5, 6});

        server.expect(requestTo("http://service.test/api/projects/sync"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {
                          "success": true,
                          "message": "项目已发布",
                          "data": {
                            "id": "remote-2",
                            "clientProjectId": "p2",
                            "name": "我的家",
                            "status": "PUBLISHED",
                            "planUrl": "/api/projects/remote-2/plan",
                            "thumbnailUrl": "/api/projects/remote-2/thumbnail",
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

        PublishedProject published = service.publish("p2", "token");

        assertThat(published.finalGlbUrl()).isNull();
        server.verify();
    }

    private Project project(String id) {
        return new Project(
                id,
                "我的家",
                100L,
                200L,
                "plan.png",
                "plan.png",
                "image/png",
                800,
                600,
                "thumbnail.png",
                null, null, null, null, null, null, null,
                "{}",
                4
        );
    }

    private byte[] glb(int length) {
        byte[] bytes = new byte[length];
        bytes[0] = 'g';
        bytes[1] = 'l';
        bytes[2] = 'T';
        bytes[3] = 'F';
        bytes[4] = 2;
        bytes[8] = (byte) (length & 0xff);
        bytes[9] = (byte) ((length >> 8) & 0xff);
        bytes[10] = (byte) ((length >> 16) & 0xff);
        bytes[11] = (byte) ((length >> 24) & 0xff);
        return bytes;
    }
}
