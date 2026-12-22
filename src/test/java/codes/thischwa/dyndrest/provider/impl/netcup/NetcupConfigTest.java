package codes.thischwa.dyndrest.provider.impl.netcup;

import static org.junit.jupiter.api.Assertions.assertEquals;

import codes.thischwa.dyndrest.AbstractNetcupTest;
import codes.thischwa.dyndrest.provider.Provider;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class NetcupConfigTest extends AbstractNetcupTest {

  @Autowired private NetcupConfig config;
  @Autowired private Provider provider;

  @Test
  void bindsNetcupPropertiesAndCreatesNetcupProvider() {
    assertEquals("https://api.netcup.com/v1", config.baseUrl());
    assertEquals(61, config.defaultTtl());
    assertEquals(Duration.ofSeconds(11), config.connectTimeout());
    assertEquals(Duration.ofSeconds(31), config.responseTimeout());
    assertEquals(Duration.ofSeconds(121), config.changesetTimeout());
    assertEquals("test-netcup-api-key", config.apiKey());
    assertEquals(NetcupProvider.class, provider.getClass());
  }
}
