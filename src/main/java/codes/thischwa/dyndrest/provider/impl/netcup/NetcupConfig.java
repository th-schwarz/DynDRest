package codes.thischwa.dyndrest.provider.impl.netcup;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for Netcup DNS, activated when `dyndrest.provider` is `netcup`.
 *
 * @param baseUrl the Netcup API base URL
 * @param defaultTtl the default TTL for created DNS records
 * @param connectTimeout the timeout for establishing a connection
 * @param responseTimeout the timeout for API responses
 * @param changesetTimeout the timeout for applying changesets
 * @param apiKey the Netcup API key
 */
@ConditionalOnProperty(name = "dyndrest.provider", havingValue = "netcup")
@ConfigurationProperties(prefix = "netcup")
public record NetcupConfig(
    @Nullable String baseUrl,
    int defaultTtl,
    @Nullable Duration connectTimeout,
    @Nullable Duration responseTimeout,
    @Nullable Duration changesetTimeout,
    String apiKey) {}
