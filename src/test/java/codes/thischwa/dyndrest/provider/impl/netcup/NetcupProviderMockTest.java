package codes.thischwa.dyndrest.provider.impl.netcup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import codes.thischwa.dyndrest.model.HostEnriched;
import codes.thischwa.dyndrest.model.HostInfoHolder;
import codes.thischwa.dyndrest.model.IpSetting;
import codes.thischwa.dyndrest.model.Zone;
import codes.thischwa.dyndrest.model.config.AppConfig;
import codes.thischwa.dyndrest.provider.ProviderException;
import codes.thischwa.dyndrest.server.config.DynamicSecurityChainManager;
import codes.thischwa.dyndrest.service.HostZoneService;
import codes.thischwa.dyndrest.service.ZoneUpdaterService;
import codes.thischwa.netcup.NcDnsClient;
import codes.thischwa.netcup.NetcupApiException;
import codes.thischwa.netcup.model.RecordEntity;
import codes.thischwa.netcup.model.RecordType;
import codes.thischwa.netcup.model.ZoneEntity;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class NetcupProviderMockTest {

  private NetcupProvider provider;
  private NcDnsClient ncDnsClient;
  private HostZoneService hostZoneService;
  private ZoneEntity zoneEntity;

  @BeforeEach
  void setUp() throws NetcupApiException {
    AppConfig appConfig = mock(AppConfig.class);
    NetcupConfig config = mock(NetcupConfig.class);
    when(config.defaultTtl()).thenReturn(300);
    when(config.apiKey()).thenReturn("test-api-key");
    when(config.connectTimeout()).thenReturn(Duration.ofSeconds(10));
    when(config.responseTimeout()).thenReturn(Duration.ofSeconds(30));
    when(config.changesetTimeout()).thenReturn(Duration.ofSeconds(120));

    hostZoneService = mock(HostZoneService.class);
    ZoneUpdaterService zoneUpdaterService = mock(ZoneUpdaterService.class);
    DynamicSecurityChainManager securityChainManager = mock(DynamicSecurityChainManager.class);

    provider = new NetcupProvider(appConfig, config, hostZoneService, zoneUpdaterService, securityChainManager);
    ncDnsClient = mock(NcDnsClient.class);
    provider.ncDnsClient = ncDnsClient;

    zoneEntity = new ZoneEntity();
    zoneEntity.setName("example.com");
    zoneEntity.setId("zone-id-123");
    HostEnriched host = new HostEnriched();
    host.setZone("example.com");
    when(hostZoneService.getHost("test.example.com")).thenReturn(Optional.of(host));
    when(ncDnsClient.zoneGet("example.com")).thenReturn(Optional.of(zoneEntity));
  }

  @Test
  void createsUpdatesAndDeletesRecordsWithFreshRevisionRecords()
      throws NetcupApiException, ProviderException {
    RecordEntity existingRecord = record("record-id-123", "test", RecordType.A, "192.0.2.1");
    when(ncDnsClient.recordListBySubdomain(zoneEntity, "test", RecordType.A))
        .thenReturn(List.of(), List.of(existingRecord), List.of(existingRecord));
    when(ncDnsClient.recordListBySubdomain(zoneEntity, "test", RecordType.AAAA))
        .thenReturn(List.of(), List.of(), List.of());

    provider.addOrUpdate("test.example.com", setting("192.0.2.1", null));
    provider.addOrUpdate("test.example.com", setting("192.0.2.2", null));
    provider.addOrUpdate("test.example.com", new IpSetting());

    verify(ncDnsClient).recordCreateSubdomain(zoneEntity, "test", 300, RecordType.A, "192.0.2.1");
    verify(ncDnsClient).recordUpdate(zoneEntity, existingRecord);
    verify(ncDnsClient).recordDelete(zoneEntity, existingRecord);
    assertEquals("192.0.2.2", existingRecord.getContent());
  }

  @Test
  void returnsCurrentIpv4AndIpv6Addresses() throws NetcupApiException, ProviderException {
    RecordEntity ipv4Record = record("a-id", "test", RecordType.A, "192.0.2.1");
    RecordEntity ipv6Record = record("aaaa-id", "test", RecordType.AAAA, "2001:db8::1");
    when(ncDnsClient.recordListBySubdomain(zoneEntity, "test", RecordType.A, RecordType.AAAA))
        .thenReturn(List.of(ipv4Record, ipv6Record));

    IpSetting actual = provider.info("test.example.com");

    assertEquals("192.0.2.1", actual.ipv4ToString());
    assertEquals("2001:db8:0:0:0:0:0:1", actual.ipv6ToString());
  }

  @Test
  void appliesCreatesAndFreshRecordUpdatesInOneBatch() throws NetcupApiException, ProviderException {
    RecordEntity existingRecord = record("current-record-id", "update", RecordType.A, "192.0.2.1");
    when(ncDnsClient.recordListBySubdomain(zoneEntity, "update", RecordType.A, RecordType.AAAA))
        .thenReturn(List.of(existingRecord));
    HostInfoHolder create = hostInfo("create", setting("192.0.2.2", null));
    HostInfoHolder update = hostInfo("update", setting("192.0.2.3", null));

    provider.patch("example.com", List.of(create), List.of(update), null);

    @SuppressWarnings({"unchecked", "rawtypes"})
    ArgumentCaptor<List<RecordEntity>> creates = ArgumentCaptor.forClass((Class) List.class);
    @SuppressWarnings({"unchecked", "rawtypes"})
    ArgumentCaptor<List<RecordEntity>> updates = ArgumentCaptor.forClass((Class) List.class);
    verify(ncDnsClient).recordBatch(eq(zoneEntity), creates.capture(), updates.capture(), isNull());
    assertEquals(1, creates.getValue().size());
    assertEquals("create", creates.getValue().get(0).getName());
    assertEquals("192.0.2.2", creates.getValue().get(0).getContent());
    assertEquals(1, updates.getValue().size());
    assertEquals("current-record-id", updates.getValue().get(0).getId());
    assertEquals("192.0.2.3", updates.getValue().get(0).getContent());
  }

  @Test
  void deletesRecordsForFqdnsAndSubdomainsInOneBatch() throws NetcupApiException, ProviderException {
    RecordEntity fqdnARecord = record("fqdn-a", "remove", RecordType.A, "192.0.2.1");
    RecordEntity fqdnAaaaRecord = record("fqdn-aaaa", "remove", RecordType.AAAA, "2001:db8::1");
    RecordEntity sldARecord = record("sld-a", "legacy", RecordType.A, "192.0.2.2");
    when(ncDnsClient.recordListBySubdomain(zoneEntity, "remove", RecordType.A, RecordType.AAAA))
        .thenReturn(List.of(fqdnARecord, fqdnAaaaRecord));
    when(ncDnsClient.recordListBySubdomain(zoneEntity, "legacy", RecordType.A, RecordType.AAAA))
        .thenReturn(List.of(sldARecord));

    provider.patch("example.com", null, null, List.of("remove.example.com", "legacy"));

    @SuppressWarnings({"unchecked", "rawtypes"})
    ArgumentCaptor<List<RecordEntity>> deletes = ArgumentCaptor.forClass((Class) List.class);
    verify(ncDnsClient).recordBatch(eq(zoneEntity), eq(List.of()), eq(List.of()), deletes.capture());
    assertEquals(List.of(fqdnARecord, fqdnAaaaRecord, sldARecord), deletes.getValue());
  }

  @Test
  void wrapsImmutableRecordApiErrorsAsProviderExceptions() throws NetcupApiException {
    RecordEntity immutableRecord = record("immutable-id", "test", RecordType.A, "192.0.2.1");
    immutableRecord.setImmutable(true);
    when(ncDnsClient.recordListBySubdomain(zoneEntity, "test", RecordType.A)).thenReturn(List.of(immutableRecord));
    when(ncDnsClient.recordUpdate(zoneEntity, immutableRecord)).thenThrow(new NetcupApiException("immutable"));

    assertThrows(
        ProviderException.class,
        () -> provider.addOrUpdate("test.example.com", setting("192.0.2.2", null)));
  }

  @Test
  void throwsProviderExceptionWhenZoneIsMissingForHostOperations() throws NetcupApiException {
    when(ncDnsClient.zoneGet("example.com")).thenReturn(Optional.empty());

    assertThrows(ProviderException.class, () -> provider.info("test.example.com"));
    assertThrows(ProviderException.class, () -> provider.addOrUpdate("test.example.com", new IpSetting()));
  }

  @Test
  void throwsProviderExceptionWhenZoneIsMissingForPatch() throws NetcupApiException {
    when(ncDnsClient.zoneGet("example.com")).thenReturn(Optional.empty());

    assertThrows(ProviderException.class, () -> provider.patch("example.com", null, null, null));
  }

  @Test
  void throwsProviderExceptionWhenZoneIsMissingForConfiguredHosts() throws NetcupApiException {
    HostEnriched host = new HostEnriched();
    host.setZone("example.com");
    when(ncDnsClient.zoneGet("example.com")).thenReturn(Optional.empty());

    assertThrows(ProviderException.class, () -> provider.getCurrentConfiguredHosts(List.of(host)));
  }

  @Test
  void rejectsConfirmationWhenZoneIsMissing() throws NetcupApiException {
    Zone zone = mock(Zone.class);
    when(zone.getName()).thenReturn("example.com");
    when(ncDnsClient.zoneGet("example.com")).thenReturn(Optional.empty());

    assertThrows(IllegalArgumentException.class, () -> provider.confirmZone(zone));
  }

  private HostInfoHolder hostInfo(String sld, IpSetting ipSetting) {
    HostEnriched host = new HostEnriched();
    host.setZone("example.com");
    host.setSld(sld);
    return HostInfoHolder.of(host, ipSetting);
  }

  private IpSetting setting(String ipv4, String ipv6) {
    IpSetting ipSetting = new IpSetting();
    ipSetting.setIpv4(ipv4);
    ipSetting.setIpv6(ipv6);
    return ipSetting;
  }

  private RecordEntity record(String id, String sld, RecordType type, String content) {
    RecordEntity record = RecordEntity.build(sld, type, 300, content);
    record.setId(id);
    return record;
  }
}
