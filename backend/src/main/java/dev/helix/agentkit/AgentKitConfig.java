package dev.helix.agentkit;

import dev.helix.mcp.McpProperties;
import dev.helix.wecom.WecomProperties;
import dev.helix.wecom.archive.WecomArchiveProperties;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@EnableConfigurationProperties({ AgentKitProperties.class, ObjectStorageProperties.class, WecomProperties.class,
		WecomArchiveProperties.class, McpProperties.class })
public class AgentKitConfig {
}
