package codes.thischwa.dyndrest.provider.impl.netcup;

import codes.thischwa.dyndrest.model.config.AppConfig;
import codes.thischwa.dyndrest.provider.Provider;
import codes.thischwa.dyndrest.server.config.DynamicSecurityChainManager;
import codes.thischwa.dyndrest.service.HostZoneService;
import codes.thischwa.dyndrest.service.ZoneUpdaterService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

/** Configures the Netcup DNS provider when it is selected. */
@ConditionalOnProperty(name = "dyndrest.provider", havingValue = "netcup")
@Component
public class NetcupConfigurator {

  private final AppConfig appConfig;
  private final NetcupConfig config;
  private final HostZoneService hostZoneService;
  private final DynamicSecurityChainManager securityChainManager;
  private final ZoneUpdaterService zoneUpdaterService;

  /**
   * Creates the configurator for the selected Netcup provider.
   *
   * @param appConfig the application configuration
   * @param config the Netcup-specific configuration
   * @param hostZoneService the service for maintaining hosts and zones
   * @param securityChainManager the security chain manager
   * @param zoneUpdaterService the service for managing zone updates
   */
  public NetcupConfigurator(
      AppConfig appConfig,
      NetcupConfig config,
      HostZoneService hostZoneService,
      DynamicSecurityChainManager securityChainManager,
      ZoneUpdaterService zoneUpdaterService) {
    this.appConfig = appConfig;
    this.config = config;
    this.hostZoneService = hostZoneService;
    this.securityChainManager = securityChainManager;
    this.zoneUpdaterService = zoneUpdaterService;
  }

  /** Creates the Netcup provider bean. */
  @Bean
  Provider provider() {
    return new NetcupProvider(
        appConfig, config, hostZoneService, zoneUpdaterService, securityChainManager);
  }
}
