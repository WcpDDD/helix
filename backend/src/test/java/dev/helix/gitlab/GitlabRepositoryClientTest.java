package dev.helix.gitlab;

import java.util.Base64;

import org.junit.jupiter.api.Test;

import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GitlabRepositoryClientTest {

	@Test
	void commitWritesTheRemoteBoardOnItsCurrentCommit() {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		GitlabRepositoryClient client = new GitlabRepositoryClient(builder.build());
		String project = "https://hackers.oalite.com/api/v4/projects/qingflow-develop%2Fqingflow-workspace";
		server.expect(requestTo(project))
				.andExpect(method(HttpMethod.GET))
				.andExpect(header("Authorization", "Bearer tok"))
				.andRespond(withSuccess("{\"default_branch\":\"main\"}", MediaType.APPLICATION_JSON));
		server.expect(requestTo(project + "/repository/files/board.yaml?ref=main"))
				.andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess(
						"{\"content\":\"" + Base64.getEncoder().encodeToString("version: 1\n".getBytes())
								+ "\",\"encoding\":\"base64\",\"last_commit_id\":\"abc\"}",
						MediaType.APPLICATION_JSON));
		server.expect(requestTo(project + "/repository/files/board.yaml"))
				.andExpect(method(HttpMethod.PUT))
				.andExpect(content().json("""
						{"branch":"main","content":"version: 2\\n","commit_message":"更新 board.yaml","last_commit_id":"abc"}
						"""))
				.andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

		GitlabRepositoryClient.RemoteFile remote = client.repositoryFile("tok", "hackers.oalite.com", "qingflow-develop",
				"qingflow-workspace", "board.yaml");
		assertThat(remote.content()).isEqualTo("version: 1\n");
		assertThat(remote.missing()).isFalse();
		client.commitFile("tok", "hackers.oalite.com", "qingflow-develop", "qingflow-workspace", "board.yaml", remote,
				"version: 2\n", "更新 board.yaml");
		server.verify();
	}

}
