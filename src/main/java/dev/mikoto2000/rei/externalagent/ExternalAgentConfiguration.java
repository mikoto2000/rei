package dev.mikoto2000.rei.externalagent;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** 外部エージェントの構成要素を接続し、設定に従って利用できるようにする。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({CodexProperties.class, ClaudeCodeProperties.class})
public class ExternalAgentConfiguration {}
