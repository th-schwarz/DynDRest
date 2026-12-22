package codes.thischwa.dyndrest.provider.impl.netcup;

import codes.thischwa.dyndrest.model.HostEnriched;
import codes.thischwa.dyndrest.model.HostInfoHolder;
import codes.thischwa.dyndrest.model.IpSetting;
import codes.thischwa.dyndrest.model.Zone;
import codes.thischwa.dyndrest.model.config.AppConfig;
import codes.thischwa.dyndrest.provider.ProviderException;
import codes.thischwa.dyndrest.provider.impl.GenericProvider;
import codes.thischwa.dyndrest.server.config.DynamicSecurityChainManager;
import codes.thischwa.dyndrest.service.HostZoneService;
import codes.thischwa.dyndrest.service.ZoneUpdaterService;
import codes.thischwa.dyndrest.util.NetUtil;
import codes.thischwa.netcup.NcDnsClient;
import codes.thischwa.netcup.NcDnsClientBuilder;
import codes.thischwa.netcup.NetcupApiException;
import codes.thischwa.netcup.model.RecordEntity;
import codes.thischwa.netcup.model.RecordType;
import codes.thischwa.netcup.model.ZoneEntity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.InitializingBean;

/** Provider implementation for the Netcup DNS API. */
@Slf4j
public class NetcupProvider extends GenericProvider implements InitializingBean {

  NcDnsClient ncDnsClient;
  private final int defaultTtl;

  NetcupProvider(
      AppConfig appConfig,
      NetcupConfig config,
      HostZoneService hostZoneService,
      ZoneUpdaterService zoneUpdaterService,
      DynamicSecurityChainManager securityChainManager) {
    super(appConfig, securityChainManager, hostZoneService, zoneUpdaterService);
    defaultTtl = config.defaultTtl();
    NcDnsClientBuilder clientBuilder = new NcDnsClientBuilder().withApiKey(config.apiKey());
    if (config.baseUrl() != null) {
      clientBuilder.withBaseUrl(config.baseUrl());
    }
    if (config.connectTimeout() != null) {
      clientBuilder.withConnectTimeout(config.connectTimeout());
    }
    if (config.responseTimeout() != null) {
      clientBuilder.withResponseTimeout(config.responseTimeout());
    }
    if (config.changesetTimeout() != null) {
      clientBuilder.withChangesetTimeout(config.changesetTimeout());
    }
    ncDnsClient = clientBuilder.build();
  }

  @Override
  public void afterPropertiesSet() {
    validateHostZoneConfiguration();
  }

  @Override
  public void addOrUpdate(String fqdn, IpSetting ipSetting) throws ProviderException {
    ZoneEntity zone = fetchZoneFromHost(fqdn);
    String sld = getSubdomainFromHost(fqdn);
    try {
      String ipv4 = ipSetting.getIpv4() == null ? null : ipSetting.getIpv4().getHostAddress();
      String ipv6 = ipSetting.getIpv6() == null ? null : ipSetting.getIpv6().getHostAddress();
      boolean updated = sldCreateUpdateOrDeleteIp(zone, sld, ipv4, RecordType.A);
      updated |= sldCreateUpdateOrDeleteIp(zone, sld, ipv6, RecordType.AAAA);
      if (!updated) {
        log.info("*** No addOrUpdate required for host: {}", fqdn);
      }
    } catch (NetcupApiException e) {
      throw new ProviderException(e);
    }
  }

  @Override
  public IpSetting info(String fqdn) throws ProviderException {
    ZoneEntity zone = fetchZoneFromHost(fqdn);
    String sld = getSubdomainFromHost(fqdn);
    try {
      List<RecordEntity> records = ncDnsClient.recordListBySubdomain(zone, sld, RecordType.A, RecordType.AAAA);
      IpSetting ipSetting = new IpSetting();
      records.stream()
          .filter(recordEntity -> RecordType.A.getType().equals(recordEntity.getType()))
          .findFirst()
          .ifPresent(recordEntity -> ipSetting.setIpv4(recordEntity.getContent()));
      records.stream()
          .filter(recordEntity -> RecordType.AAAA.getType().equals(recordEntity.getType()))
          .findFirst()
          .ifPresent(recordEntity -> ipSetting.setIpv6(recordEntity.getContent()));
      return ipSetting;
    } catch (NetcupApiException e) {
      throw new ProviderException(e);
    }
  }

  @Override
  public void removeHostIpSettings(String fqdn) throws ProviderException {
    ZoneEntity zone;
    try {
      zone = fetchZoneFromHost(fqdn);
    } catch (IllegalArgumentException e) {
      throw new ProviderException(e);
    }
    String sld = getSubdomainFromHost(fqdn);
    try {
      List<RecordEntity> records = ncDnsClient.recordListBySubdomain(zone, sld, RecordType.A, RecordType.AAAA);
      if (!records.isEmpty()) {
        ncDnsClient.recordBatch(zone, null, null, records);
      }
    } catch (NetcupApiException e) {
      throw new ProviderException(e);
    }
  }

  @Override
  public void confirmZone(Zone myZone) throws IllegalArgumentException {
    try {
      ZoneEntity zone = ncDnsClient.zoneGet(myZone.getName());
      log.info("*** Zone confirmed: {}", zone.getName());
      for (HostEnriched host : hostZoneService.getConfiguredHosts()) {
        if (myZone.getName().equals(host.getZone()) && !hasSubdomain(zone, host.getSld())) {
          throw new ProviderException("Host isn't configured at Netcup: " + host.getFullHost());
        }
      }
    } catch (NetcupApiException | ProviderException e) {
      log.error("Error while getting zone info of {}", myZone.getName(), e);
      throw new IllegalArgumentException("Zone couldn't be confirmed.");
    }
  }

  @Override
  public List<HostInfoHolder> getCurrentConfiguredHosts(List<HostEnriched> hostsEnriched) throws ProviderException {
    Map<String, HostEnriched> hostsByString = new HashMap<>();
    for (HostEnriched host : hostsEnriched) {
      hostsByString.put(host.getFullHost(), host);
    }

    List<HostInfoHolder> hosts = new ArrayList<>();
    for (ZoneEntity zone : fetchZones(hostsEnriched).values()) {
      collectHostInfos(zone, hostsByString, hosts);
    }
    return hosts;
  }

  private Map<String, ZoneEntity> fetchZones(List<HostEnriched> hostsEnriched) throws ProviderException {
    Map<String, ZoneEntity> zones = new HashMap<>();
    for (HostEnriched host : hostsEnriched) {
      if (!zones.containsKey(host.getZone())) {
        zones.put(host.getZone(), fetchZone(host.getZone()));
      }
    }
    return zones;
  }

  private ZoneEntity fetchZone(String zoneName) throws ProviderException {
    try {
      return ncDnsClient.zoneGet(zoneName);
    } catch (NetcupApiException e) {
      throw new ProviderException("Failed to get zone: " + zoneName, e);
    }
  }

  private void collectHostInfos(
      ZoneEntity zone, Map<String, HostEnriched> hostsByString, List<HostInfoHolder> hosts) throws ProviderException {
    Map<String, List<RecordEntity>> recordsByHost = NcDnsClient.groupRecordsByFqdn(fetchIpRecords(zone));
    for (Map.Entry<String, List<RecordEntity>> entry : recordsByHost.entrySet()) {
      HostEnriched host = hostsByString.get(entry.getKey());
      if (host != null) {
        hosts.add(HostInfoHolder.of(host, toIpSetting(entry.getValue())));
      }
    }
  }

  private List<RecordEntity> fetchIpRecords(ZoneEntity zone) throws ProviderException {
    try {
      return ncDnsClient.recordListByType(zone, RecordType.A, RecordType.AAAA);
    } catch (NetcupApiException e) {
      log.error("Error while fetching IP settings of zone {}", zone.getName(), e);
      throw new ProviderException("Error while fetching IP settings.", e);
    }
  }

  private static IpSetting toIpSetting(List<RecordEntity> records) {
    IpSetting ipSetting = new IpSetting();
    findFirstContent(records, RecordType.A).ifPresent(ipSetting::setIpv4);
    findFirstContent(records, RecordType.AAAA).ifPresent(ipSetting::setIpv6);
    return ipSetting;
  }

  private static Optional<String> findFirstContent(List<RecordEntity> records, RecordType type) {
    return records.stream()
        .filter(recordEntity -> type.getType().equals(recordEntity.getType()))
        .map(RecordEntity::getContent)
        .findFirst();
  }

  @Override
  public void patch(
      String zoneName,
      @Nullable List<HostInfoHolder> creates,
      @Nullable List<HostInfoHolder> updates,
      @Nullable List<String> deletes) throws ProviderException {
    try {
      ZoneEntity zone = ncDnsClient.zoneGet(zoneName);
      List<RecordEntity> recordsToCreate = new ArrayList<>();
      List<RecordEntity> recordsToUpdate = new ArrayList<>();
      List<RecordEntity> recordsToDelete = new ArrayList<>();
      if (creates != null) {
        for (HostInfoHolder host : creates) {
          addRecordsToCreate(host.getSld(), host.getIpSetting(), recordsToCreate);
        }
      }
      if (updates != null) {
        for (HostInfoHolder host : updates) {
          addRecordsToUpdate(zone, host, recordsToCreate, recordsToUpdate);
        }
      }
      if (deletes != null) {
        for (String host : deletes) {
          String sld = getSubdomainFromDelete(host, zoneName);
          recordsToDelete.addAll(ncDnsClient.recordListBySubdomain(zone, sld, RecordType.A, RecordType.AAAA));
        }
      }
      ncDnsClient.recordBatch(zone, recordsToCreate, recordsToUpdate,
          recordsToDelete.isEmpty() ? null : recordsToDelete);
    } catch (NetcupApiException e) {
      throw new ProviderException(e);
    }
  }

  ZoneEntity fetchZoneFromHost(String fqdn) throws ProviderException {
    Optional<HostEnriched> optHost = hostZoneService.getHost(fqdn);
    if (optHost.isEmpty()) {
      throw new IllegalArgumentException("Host isn't configured: " + fqdn);
    }
    try {
      return ncDnsClient.zoneGet(optHost.get().getZone());
    } catch (NetcupApiException e) {
      throw new ProviderException("Failed to get zone for host: " + fqdn, e);
    }
  }

  private String getSubdomainFromHost(String host) {
    return host.substring(0, host.indexOf('.'));
  }

  private String getSubdomainFromDelete(String host, String zone) {
    String zoneSuffix = "." + zone;
    return host.endsWith(zoneSuffix) ? host.substring(0, host.length() - zoneSuffix.length()) : host;
  }

  private boolean sldCreateUpdateOrDeleteIp(
      ZoneEntity zone, String sld, @Nullable String ip, RecordType type) throws NetcupApiException {
    List<RecordEntity> records = ncDnsClient.recordListBySubdomain(zone, sld, type);
    if (records.isEmpty()) {
      if (ip != null) {
        ncDnsClient.recordCreateSubdomain(zone, sld, defaultTtl, type, ip);
        log.debug("Created new record successful for host {} of type {} with IP {}", sld, type, ip);
        return true;
      }
      return false;
    }

    RecordEntity recordEntity = records.get(0);
    if (ip == null) {
      ncDnsClient.recordDelete(zone, recordEntity);
      return true;
    }
    if (!NetUtil.ipEquals(recordEntity.getContent(), ip)) {
      recordEntity.setContent(ip);
      ncDnsClient.recordUpdate(zone, recordEntity);
      return true;
    }
    return false;
  }

  private boolean hasSubdomain(ZoneEntity zone, String sld) throws NetcupApiException {
    return !ncDnsClient.recordListBySubdomain(zone, sld, RecordType.A, RecordType.AAAA).isEmpty();
  }

  private void addRecordsToCreate(String sld, IpSetting ipSetting, List<RecordEntity> records) {
    if (ipSetting.getIpv4() != null) {
      records.add(RecordEntity.build(sld, RecordType.A, defaultTtl, ipSetting.getIpv4().getHostAddress()));
    }
    if (ipSetting.getIpv6() != null) {
      records.add(RecordEntity.build(sld, RecordType.AAAA, defaultTtl, ipSetting.getIpv6().getHostAddress()));
    }
  }

  private void addRecordsToUpdate(
      ZoneEntity zone,
      HostInfoHolder host,
      List<RecordEntity> recordsToCreate,
      List<RecordEntity> recordsToUpdate) throws NetcupApiException {
    IpSetting ipSetting = host.getIpSetting();
    if (ipSetting.isNotSet()) {
      return;
    }
    List<RecordEntity> currentRecords =
        ncDnsClient.recordListBySubdomain(zone, host.getSld(), RecordType.A, RecordType.AAAA);
    String ipv4 = ipSetting.getIpv4() == null ? null : ipSetting.getIpv4().getHostAddress();
    String ipv6 = ipSetting.getIpv6() == null ? null : ipSetting.getIpv6().getHostAddress();
    addRecordToUpdate(host.getSld(), RecordType.A, ipv4,
        currentRecords, recordsToCreate, recordsToUpdate);
    addRecordToUpdate(host.getSld(), RecordType.AAAA, ipv6,
        currentRecords, recordsToCreate, recordsToUpdate);
  }

  private void addRecordToUpdate(
      String sld,
      RecordType type,
      @Nullable String ip,
      List<RecordEntity> currentRecords,
      List<RecordEntity> recordsToCreate,
      List<RecordEntity> recordsToUpdate) {
    if (ip == null) {
      return;
    }
    RecordEntity currentRecord = currentRecords.stream()
        .filter(recordEntity -> type.getType().equals(recordEntity.getType()))
        .findFirst()
        .orElse(null);
    if (currentRecord == null) {
      recordsToCreate.add(RecordEntity.build(sld, type, defaultTtl, ip));
    } else if (!NetUtil.ipEquals(currentRecord.getContent(), ip)) {
      currentRecord.setContent(ip);
      recordsToUpdate.add(currentRecord);
    }
  }
}
