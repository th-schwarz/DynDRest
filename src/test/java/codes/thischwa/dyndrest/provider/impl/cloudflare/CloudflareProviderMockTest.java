package codes.thischwa.dyndrest.provider.impl.cloudflare;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import codes.thischwa.cf.CfDnsClient;
import codes.thischwa.cf.CloudflareApiException;
import codes.thischwa.cf.model.RecordEntity;
import codes.thischwa.cf.model.RecordType;
import codes.thischwa.cf.model.ZoneEntity;
import codes.thischwa.dyndrest.model.HostEnriched;
import codes.thischwa.dyndrest.model.HostInfoHolder;
import codes.thischwa.dyndrest.model.IpSetting;
import codes.thischwa.dyndrest.model.Zone;
import codes.thischwa.dyndrest.model.config.AppConfig;
import codes.thischwa.dyndrest.provider.ProviderException;
import codes.thischwa.dyndrest.server.config.DynamicSecurityChainManager;
import codes.thischwa.dyndrest.service.HostZoneService;
import codes.thischwa.dyndrest.service.ZoneUpdaterService;
import java.net.Inet4Address;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CloudflareProviderMockTest {

	private CloudflareProvider provider;
	private CfDnsClient cfDnsClient;
	private HostZoneService hostZoneService;
	private ZoneEntity zoneEntity;

	@BeforeEach
	void setUp() {
		AppConfig appConfig = mock(AppConfig.class);
		CloudflareConfig config = mock(CloudflareConfig.class);
		when(config.defaultTtl()).thenReturn(300);
		when(config.email()).thenReturn("test@example.com");
		when(config.apiKey()).thenReturn("test-api-key");
		when(config.connectTimeout()).thenReturn(Duration.ofSeconds(10));
		when(config.responseTimeout()).thenReturn(Duration.ofSeconds(30));

		hostZoneService = mock(HostZoneService.class);
		ZoneUpdaterService zoneUpdaterService = mock(ZoneUpdaterService.class);
		DynamicSecurityChainManager securityChainManager = mock(DynamicSecurityChainManager.class);

		provider = new CloudflareProvider(appConfig, config, hostZoneService, zoneUpdaterService, securityChainManager);
		cfDnsClient = mock(CfDnsClient.class);
		provider.cfDnsClient = cfDnsClient;

		zoneEntity = new ZoneEntity();
		zoneEntity.setName("example.com");
		zoneEntity.setId("zone-id-123");
	}

	@Test
	void testCreateAddOrUpdateDeleteRecord() throws CloudflareApiException, ProviderException, UnknownHostException {
		String host = "test.example.com";
		String sld = "test";
		Inet4Address ipv4 = (Inet4Address) Inet4Address.getByName("192.0.2.1");
		Inet4Address ipv4Updated = (Inet4Address) Inet4Address.getByName("192.0.2.2");

		HostEnriched hostEnriched = mock(HostEnriched.class);
		when(hostEnriched.getZone()).thenReturn("example.com");
		when(hostZoneService.getHost(host)).thenReturn(Optional.of(hostEnriched));
		when(cfDnsClient.zoneGet("example.com")).thenReturn(Optional.of(zoneEntity));

		// CREATE: No existing records, create new A record
		when(cfDnsClient.recordListBySubdomain(eq(zoneEntity), eq(sld), eq(RecordType.A)))
				.thenReturn(Collections.emptyList());
		when(cfDnsClient.recordListBySubdomain(eq(zoneEntity), eq(sld), eq(RecordType.AAAA)))
				.thenReturn(Collections.emptyList());

		IpSetting createIpSetting = new IpSetting();
		createIpSetting.setIpv4(ipv4);
		provider.addOrUpdate(host, createIpSetting);

		ArgumentCaptor<RecordEntity> createCaptor = ArgumentCaptor.forClass(RecordEntity.class);
		verify(cfDnsClient, times(1)).recordCreate(eq(zoneEntity), createCaptor.capture());
		RecordEntity createdRecord = createCaptor.getValue();
		assertEquals(sld, createdRecord.getName());
		assertEquals(RecordType.A.getType(), createdRecord.getType());
		assertEquals("192.0.2.1", createdRecord.getContent());
		assertEquals(300, createdRecord.getTtl());

		// UPDATE: Existing record with different IP, addOrUpdate it
		RecordEntity existingRecord = new RecordEntity();
		existingRecord.setId("record-id-123");
		existingRecord.setName(sld);
		existingRecord.setType(RecordType.A.getType());
		existingRecord.setContent("192.0.2.1");
		existingRecord.setTtl(300);

		when(cfDnsClient.recordListBySubdomain(eq(zoneEntity), eq(sld), eq(RecordType.A)))
				.thenReturn(Collections.singletonList(existingRecord));

		IpSetting updateIpSetting = new IpSetting();
		updateIpSetting.setIpv4(ipv4Updated);
		provider.addOrUpdate(host, updateIpSetting);

		ArgumentCaptor<RecordEntity> updateCaptor = ArgumentCaptor.forClass(RecordEntity.class);
		verify(cfDnsClient, times(1)).recordUpdate(eq(zoneEntity), updateCaptor.capture());
		RecordEntity updatedRecord = updateCaptor.getValue();
		assertEquals("192.0.2.2", updatedRecord.getContent());

		// DELETE: Set IP to null, delete the record
		when(cfDnsClient.recordListBySubdomain(eq(zoneEntity), eq(sld), eq(RecordType.A)))
				.thenReturn(Collections.singletonList(existingRecord));

		IpSetting deleteIpSetting = new IpSetting();
		provider.addOrUpdate(host, deleteIpSetting);

		verify(cfDnsClient, times(1)).recordDelete(eq(zoneEntity), eq(existingRecord));
	}

	@Test
	void deletesRecordsForFqdnsAndSubdomainsInOneBatch() throws CloudflareApiException, ProviderException {
		RecordEntity fqdnARecord = record("remove", RecordType.A, "192.0.2.1");
		RecordEntity fqdnAaaaRecord = record("remove", RecordType.AAAA, "2001:db8::1");
		RecordEntity sldARecord = record("legacy", RecordType.A, "192.0.2.2");
		when(cfDnsClient.zoneGet("example.com")).thenReturn(Optional.of(zoneEntity));
		when(cfDnsClient.recordListBySubdomain(zoneEntity, "remove", RecordType.A, RecordType.AAAA))
				.thenReturn(List.of(fqdnARecord, fqdnAaaaRecord));
		when(cfDnsClient.recordListBySubdomain(zoneEntity, "legacy", RecordType.A, RecordType.AAAA))
				.thenReturn(List.of(sldARecord));

		provider.patch("example.com", null, null, List.of("remove.example.com", "legacy"));

		@SuppressWarnings({"unchecked", "rawtypes"})
		ArgumentCaptor<List<RecordEntity>> deletes = ArgumentCaptor.forClass((Class) List.class);
		verify(cfDnsClient).recordBatch(eq(zoneEntity), isNull(), isNull(), isNull(), deletes.capture());
		assertEquals(List.of(fqdnARecord, fqdnAaaaRecord, sldARecord), deletes.getValue());
	}

	@Test
	void updatesExistingRecordsAndCreatesMissingRecordTypesInOneBatch()
			throws CloudflareApiException, ProviderException, UnknownHostException {
		RecordEntity existingARecord = record("update", RecordType.A, "192.0.2.1");
		existingARecord.setId("existing-a-id");
		when(cfDnsClient.zoneGet("example.com")).thenReturn(Optional.of(zoneEntity));
		when(cfDnsClient.recordListBySubdomain(zoneEntity, "update", RecordType.A, RecordType.AAAA))
				.thenReturn(List.of(existingARecord));

		HostEnriched host = new HostEnriched();
		host.setZone("example.com");
		host.setSld("update");
		HostInfoHolder update = HostInfoHolder.of(host, new IpSetting("192.0.2.2", "2001:db8::2"));

		provider.patch("example.com", null, List.of(update), null);

		@SuppressWarnings({"unchecked", "rawtypes"})
		ArgumentCaptor<List<RecordEntity>> creates = ArgumentCaptor.forClass((Class) List.class);
		@SuppressWarnings({"unchecked", "rawtypes"})
		ArgumentCaptor<List<RecordEntity>> updates = ArgumentCaptor.forClass((Class) List.class);
		verify(cfDnsClient).recordBatch(eq(zoneEntity), creates.capture(), updates.capture(), isNull(), isNull());
		assertEquals(1, creates.getValue().size());
		assertEquals("update", creates.getValue().get(0).getName());
		assertEquals(RecordType.AAAA.getType(), creates.getValue().get(0).getType());
		assertEquals("2001:db8:0:0:0:0:0:2", creates.getValue().get(0).getContent());
		assertEquals(1, updates.getValue().size());
		assertEquals("existing-a-id", updates.getValue().get(0).getId());
		assertEquals("192.0.2.2", updates.getValue().get(0).getContent());
	}

	@Test
	void throwsProviderExceptionWhenZoneIsMissingForHostOperations() throws CloudflareApiException {
		String host = "test.example.com";
		HostEnriched hostEnriched = new HostEnriched();
		hostEnriched.setZone("example.com");
		when(hostZoneService.getHost(host)).thenReturn(Optional.of(hostEnriched));
		when(cfDnsClient.zoneGet("example.com")).thenReturn(Optional.empty());

		assertThrows(ProviderException.class, () -> provider.info(host));
		assertThrows(ProviderException.class, () -> provider.addOrUpdate(host, new IpSetting()));
	}

	@Test
	void throwsProviderExceptionWhenZoneIsMissingForPatch() throws CloudflareApiException {
		when(cfDnsClient.zoneGet("example.com")).thenReturn(Optional.empty());

		assertThrows(ProviderException.class, () -> provider.patch("example.com", null, null, null));
	}

	@Test
	void throwsProviderExceptionWhenZoneIsMissingForConfiguredHosts() throws CloudflareApiException {
		HostEnriched host = new HostEnriched();
		host.setZone("example.com");
		when(cfDnsClient.zoneGet("example.com")).thenReturn(Optional.empty());

		assertThrows(ProviderException.class, () -> provider.getCurrentConfiguredHosts(List.of(host)));
	}

	@Test
	void rejectsConfirmationWhenZoneIsMissing() throws CloudflareApiException {
		Zone zone = mock(Zone.class);
		when(zone.getName()).thenReturn("example.com");
		when(cfDnsClient.zoneGet("example.com")).thenReturn(Optional.empty());

		assertThrows(IllegalArgumentException.class, () -> provider.confirmZone(zone));
	}

	private RecordEntity record(String name, RecordType type, String content) {
		RecordEntity record = new RecordEntity();
		record.setName(name);
		record.setType(type.getType());
		record.setContent(content);
		return record;
	}
}