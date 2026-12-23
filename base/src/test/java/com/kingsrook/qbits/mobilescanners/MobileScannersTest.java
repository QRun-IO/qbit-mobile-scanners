/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

package com.kingsrook.qbits.mobilescanners;


import java.io.Serializable;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import com.kingsrook.qqq.backend.core.actions.permissions.PermissionsHelper;
import com.kingsrook.qqq.backend.core.actions.processes.RunProcessAction;
import com.kingsrook.qqq.backend.core.actions.tables.GetAction;
import com.kingsrook.qqq.backend.core.actions.tables.InsertAction;
import com.kingsrook.qqq.backend.core.actions.tables.QueryAction;
import com.kingsrook.qqq.backend.core.actions.tables.UpdateAction;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QBadRequestException;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.instances.QInstanceValidator;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunBackendStepInput;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunProcessInput;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunProcessOutput;
import com.kingsrook.qqq.backend.core.model.actions.tables.get.GetInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.insert.InsertInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QueryInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.update.UpdateInput;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.QAuthenticationType;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.authentication.AuthScope;
import com.kingsrook.qqq.backend.core.model.metadata.authentication.QAuthenticationMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.code.QCodeReference;
import com.kingsrook.qqq.backend.core.model.metadata.layout.QAppMetaData;
import com.kingsrook.qqq.backend.core.model.session.QCredentialScope;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import com.kingsrook.qqq.backend.core.model.session.QUser;
import com.kingsrook.qqq.backend.core.modules.authentication.QSessionStoreHelper;
import com.kingsrook.qqq.backend.core.modules.authentication.QSessionStoreProviderInterface;
import com.kingsrook.qqq.backend.core.modules.authentication.QSessionStoreRegistry;
import com.kingsrook.qqq.backend.core.modules.authentication.implementations.MockAuthenticationModule;
import com.kingsrook.qqq.backend.module.rdbms.model.metadata.RDBMSBackendMetaData;
import com.kingsrook.qqq.backend.module.rdbms.model.metadata.RDBMSTableBackendDetails;
import com.kingsrook.qqq.middleware.javalin.specs.v1.LogoutSpecV1;
import com.kingsrook.qqq.middleware.javalin.specs.v1.MiddlewareVersionV1;
import io.javalin.Javalin;
import io.javalin.apibuilder.ApiBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;


/*******************************************************************************
 ** Real H2 persistence, permission boundaries and asynchronous device isolation.
 *******************************************************************************/
class MobileScannersTest
{
   private QInstance instance;
   private QSession scanner;
   private QSession admin;
   private String jdbcUrl;



   /***************************************************************************
    ** Each test receives an isolated database using the shipped schema.
    ***************************************************************************/
   /***************************************************************************
    ** PostgreSQL 17 variant (opt-in with -Dmobile.pg=true): one fresh database per test in a
    ** Testcontainers PostgreSQL; the schema is the shipped PostgreSQL file.
    ***************************************************************************/
   private static org.testcontainers.containers.PostgreSQLContainer<?> postgres;
   private String dbUser = "sa";
   private String dbPassword = "";
   private String schemaResource = "/db/mobile-scanners-h2.sql";
   private boolean pg;

   /***************************************************************************
    ** QQQ quotes every identifier it issues, so direct SQL against the PostgreSQL schema
    ** must quote the camelCase names too (string literals are left alone).
    ***************************************************************************/
   private String q(String statement)
   {
      if(!pg)
      {
         return (statement);
      }
      java.util.regex.Matcher literals = java.util.regex.Pattern.compile("('(?:[^']|'')*')|\\b([a-z]+(?:[A-Z][A-Za-z0-9]*)+)\\b").matcher(statement);
      StringBuilder result = new StringBuilder();
      while(literals.find())
      {
         literals.appendReplacement(result, java.util.regex.Matcher.quoteReplacement(literals.group(1) != null ? literals.group(1) : "\"" + literals.group(2) + "\""));
      }
      literals.appendTail(result);
      return (result.toString());
   }

   /***************************************************************************
    ** Choose H2 or the PostgreSQL container for this test.
    ***************************************************************************/
   private void selectDatabase() throws Exception
   {
      pg = "true".equals(System.getProperty("mobile.pg"));
      if(!pg)
      {
         jdbcUrl = "jdbc:h2:mem:mobile_" + UUID.randomUUID().toString().replace("-", "") + ";DATABASE_TO_UPPER=FALSE;DB_CLOSE_DELAY=-1";
         return;
      }
      synchronized(MobileScannersTest.class)
      {
         if(postgres == null)
         {
            postgres = new org.testcontainers.containers.PostgreSQLContainer<>("postgres:17-alpine");
            postgres.start();
         }
      }
      String database = "mobile_" + UUID.randomUUID().toString().replace("-", "");
      try(Connection admin = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()))
      {
         admin.createStatement().execute(String.join("", List.of("CREATE DATABASE ", database)));
      }
      jdbcUrl = postgres.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + database + "$1");
      dbUser = postgres.getUsername();
      dbPassword = postgres.getPassword();
      schemaResource = "/db/mobile-scanners-postgres.sql";
   }

   /***************************************************************************
    ** The backend metadata for the selected database.
    ***************************************************************************/
   private com.kingsrook.qqq.backend.core.model.metadata.QBackendMetaData backendMetaData()
   {
      if(!pg)
      {
         return (new RDBMSBackendMetaData().withName("db").withVendor("h2").withJdbcUrl(jdbcUrl).withUsername("sa"));
      }
      var backend = new com.kingsrook.qqq.backend.module.postgres.model.metadata.PostgreSQLBackendMetaData();
      backend.setName("db");
      backend.setJdbcUrl(jdbcUrl);
      backend.setUsername(dbUser);
      backend.setPassword(dbPassword);
      return (backend);
   }

   /***************************************************************************
    ** Each test receives an isolated database using the shipped schema.
    ***************************************************************************/
   @BeforeEach
   void setup() throws Exception
   {
      com.kingsrook.qqq.backend.module.rdbms.jdbc.ConnectionManager.resetConnectionProviders();
      selectDatabase();
      instance = new QInstance();
      instance.setEnforcePermissionsInCoreActions(true);
      instance.registerAuthenticationProvider(AuthScope.instanceDefault(), new QAuthenticationMetaData().withName("test").withType(QAuthenticationType.MOCK));
      instance.addBackend(backendMetaData());
      new MobileScannersQBitProducer().withConfig(new MobileScannersQBitConfig().withBackendName("db")).produce(instance, "mobile");
      assertEquals(System.getProperty("qbit.artifactVersion"),
         instance.getQBits().values().stream().filter(bit -> "qbit-mobile-scanners".equals(bit.getArtifactId())).findFirst().orElseThrow().getVersion());
      for(var table : instance.getTables().values())
      {
         table.setBackendDetails(new RDBMSTableBackendDetails().withTableName(table.getName()));
      }
      new QInstanceValidator().validate(instance);
      try(Connection connection = DriverManager.getConnection(jdbcUrl, dbUser, dbPassword))
      {
         String schema = new String(getClass().getResourceAsStream(schemaResource).readAllBytes(), StandardCharsets.UTF_8);
         for(String statement : schema.split(";"))
         {
            if(!statement.isBlank())
            {
               connection.createStatement().execute(statement);
            }
         }
      }
      scanner = new QSession().withUser(new QUser().withIdReference("scanner")).withPermission(MobilePermissions.SCAN);
      scanner.setUuid(UUID.randomUUID().toString());
      admin = new QSession().withUser(new QUser().withIdReference("admin")).withPermissions(MobilePermissions.ADMIN, MobilePermissions.SCAN);
      admin.setUuid(UUID.randomUUID().toString());
      QContext.init(instance, scanner);
   }



   /***************************************************************************
    ** No request device or QQQ thread state survives test boundaries.
    ***************************************************************************/
   @AfterEach
   void clear()
   {
      MobilePermissions.REQUEST_DEVICE.remove();
      SessionMutator.hook = null;
      QSessionStoreRegistry.getInstance().clear();
      RecordingAuthenticationModule.LOGGED_OUT.clear();
      QContext.clear();
   }



   /***************************************************************************
    ** Pending, revoked and invalid credentials cannot grant scanning access.
    ***************************************************************************/
   @Test
   void enrollmentApprovalAndRevocation() throws Exception
   {
      Map<String, Object> enrollment = enroll();
      String id = (String) enrollment.get("deviceId");
      String token = (String) enrollment.get("deviceToken");
      assertEquals("PENDING", MobileService.authenticateDevice(id, token).getValueString("status"));
      assertThrows(QException.class, () -> MobileService.authenticateDevice(id, "invalid"));
      assertThrows(QException.class, () -> bind(id));
      assertThrows(QException.class, () -> MobileService.setApproval(id, true));
      QContext.init(instance, admin);
      MobileService.setApproval(id, true);
      QContext.init(instance, scanner);
      bind(id);
      assertInstanceOf(VerifiedDeviceSession.class, QContext.getQSession());
      assertFalse(scanner instanceof VerifiedDeviceSession);
      QSession bound = QContext.getQSession();
      QContext.init(instance, admin);
      MobileService.setApproval(id, false);
      QContext.init(instance, bound);
      assertThrows(QException.class, () -> MobileService.capture(scan()));
   }



   /***************************************************************************
    ** Unchanged authority keeps the exact wrapper so scoped session state is stable.
    ***************************************************************************/
   @Test
   void repeatedCaptureRetainsSameVerifiedSession() throws Exception
   {
      bind(approvedDevice());
      QSession bound = QContext.getQSession();
      var first = MobileDeviceAuthorization.captureCurrent();
      assertSame(bound, QContext.getQSession());
      var second = MobileDeviceAuthorization.captureCurrent();
      assertSame(bound, QContext.getQSession());
      assertTrue(first.isPresent());
      assertEquals(first, second);
   }



   /***************************************************************************
    ** A retained wrapper never grants after approval, permission, binding or device changes.
    ***************************************************************************/
   @Test
   void retainedSessionRejectsChangedAuthority() throws Exception
   {
      String id = approvedDevice();
      bind(id);
      QSession bound = QContext.getQSession();
      var identity = MobileDeviceAuthorization.captureCurrent().orElseThrow();

      MobilePermissions.REQUEST_DEVICE.set(UUID.randomUUID().toString());
      assertThrows(QException.class, MobileDeviceAuthorization::captureCurrent);
      MobilePermissions.REQUEST_DEVICE.remove();
      assertSame(bound, QContext.getQSession());

      bound.setUser(new QUser().withIdReference("someoneElse"));
      assertThrows(QException.class, () -> MobileDeviceAuthorization.revalidate(identity));
      bound.setUser(new QUser().withIdReference("scanner"));
      MobileDeviceAuthorization.revalidate(identity);

      String uuid = bound.getUuid();
      bound.setUuid(UUID.randomUUID().toString());
      assertThrows(QException.class, MobileDeviceAuthorization::captureCurrent);
      bound.setUuid(uuid);

      var permissions = bound.getPermissions();
      bound.setPermissions(new HashSet<>());
      assertThrows(QException.class, MobileDeviceAuthorization::captureCurrent);
      bound.setPermissions(permissions);
      MobileDeviceAuthorization.captureCurrent();
      assertSame(bound, QContext.getQSession());

      QContext.init(instance, admin);
      MobileService.setApproval(id, false);
      QContext.init(instance, bound);
      assertThrows(QException.class, MobileDeviceAuthorization::captureCurrent);
      assertThrows(QException.class, () -> MobileDeviceAuthorization.revalidate(identity));
   }



   /***************************************************************************
    ** Credential ceilings, auth selectors, channel and keys cannot change under a retained wrapper.
    ***************************************************************************/
   @Test
   void retainedSessionRejectsCredentialScopeAndSelectorChanges() throws Exception
   {
      String id = approvedDevice();
      Set<String> apps = new HashSet<>(instance.getApps().keySet());
      Set<String> tables = new HashSet<>(instance.getTables().keySet());
      scanner.setClientChannel("token:cred-1");
      scanner.setCredentialScope(new QCredentialScope().withCredentialId("cred-1").withApps(apps).withTables(tables));
      QContext.init(instance, scanner);
      bind(id);
      QSession bound = QContext.getQSession();
      assertTrue(MobileDeviceAuthorization.captureCurrent().isPresent());
      assertSame(bound, QContext.getQSession());

      QCredentialScope scope = bound.getCredentialScope();
      assertNotSame(scanner.getCredentialScope(), scope);
      Set<String> widerTables = new HashSet<>(tables);
      widerTables.add("extraTable");
      assertUnchangedAfterRestore(bound, () -> scope.withTables(widerTables), () -> scope.withTables(tables));
      assertUnchangedAfterRestore(bound, () -> scope.withTables(null), () -> scope.withTables(tables));
      assertUnchangedAfterRestore(bound, () -> scope.withApps(null), () -> scope.withApps(apps));
      assertUnchangedAfterRestore(bound, () -> scope.withProcesses(Set.of()), () -> scope.withProcesses(null));
      assertUnchangedAfterRestore(bound, () -> scope.withReports(Set.of("r")), () -> scope.withReports(null));
      assertUnchangedAfterRestore(bound, () -> scope.withWidgets(Set.of("w")), () -> scope.withWidgets(null));
      assertUnchangedAfterRestore(bound, () -> scope.withOperationIds(Set.of("GET /x")), () -> scope.withOperationIds(null));
      assertUnchangedAfterRestore(bound, () -> scope.withReadOnly(true), () -> scope.withReadOnly(false));
      assertUnchangedAfterRestore(bound, () -> scope.withCredentialId("cred-2"), () -> scope.withCredentialId("cred-1"));
      assertUnchangedAfterRestore(bound, () -> bound.setCredentialScope(null), () -> bound.setCredentialScope(scope));
      assertUnchangedAfterRestore(bound, () -> bound.setClientChannel("web"), () -> bound.setClientChannel("token:cred-1"));
      assertUnchangedAfterRestore(bound, () -> bound.withSecurityKeyValue("tenant", "t1"), () -> bound.clearSecurityKeyValues());
      assertUnchangedAfterRestore(bound, () -> bound.withBackendVariants(Map.of("db", "other")), () -> bound.withBackendVariants(null));
      assertUnchangedAfterRestore(bound, () -> bound.withPermission(MobilePermissions.ADMIN), () -> bound.getPermissions().remove(MobilePermissions.ADMIN));
      assertSame(bound, QContext.getQSession());
   }



   /***************************************************************************
    ** Test-only post-query hook on the device read that approval/observation perform.
    ***************************************************************************/
   public static class SessionMutator extends MobileDeviceOnline
   {
      static Runnable hook;



      /***********************************************************************
       ** Run the pending change once, in the middle of the authorization checks.
       ***********************************************************************/
      @Override
      public java.util.List<QRecord> apply(java.util.List<QRecord> records)
      {
         Runnable pending = hook;
         hook = null;
         if(pending != null)
         {
            pending.run();
         }
         return super.apply(records);
      }
   }



   /***************************************************************************
    ** Grants or ceilings changed by host hooks during the checks are never retained.
    ***************************************************************************/
   @Test
   void authorityChangedDuringChecksIsNotRetained() throws Exception
   {
      String id = approvedDevice();
      Set<String> tables = new HashSet<>(instance.getTables().keySet());
      scanner.setClientChannel("token:cred-1");
      scanner.setCredentialScope(new QCredentialScope().withCredentialId("cred-1").withTables(tables));
      QContext.init(instance, scanner);
      bind(id);
      QSession bound = QContext.getQSession();
      // swap the production MobileDeviceOnline for a subclass that runs it unchanged after the observed mutation
      var role = com.kingsrook.qqq.backend.core.actions.customizers.TableCustomizers.POST_QUERY_RECORD.getRole();
      var deviceCustomizers = instance.getTable(MobileScannersQBitProducer.DEVICE).getCustomizers();
      assertEquals(MobileDeviceOnline.class.getName(), deviceCustomizers.get(role).getName());
      deviceCustomizers.put(role, new com.kingsrook.qqq.backend.core.model.metadata.code.QCodeReference(SessionMutator.class));

      // scoped first capture wraps a copy with exactly the same ceilings and grants
      QContext.init(instance, scanner);
      MobileDeviceAuthorization.captureCurrent();
      QSession wrapped = QContext.getQSession();
      assertInstanceOf(VerifiedDeviceSession.class, wrapped);
      assertNotSame(scanner.getCredentialScope(), wrapped.getCredentialScope());
      assertEquals(tables, wrapped.getCredentialScope().getTables());
      assertEquals(scanner.getPermissions(), wrapped.getPermissions());
      assertEquals("token:cred-1", wrapped.getClientChannel());

      // retained wrapper: ceiling widened mid-check
      QContext.init(instance, bound);
      SessionMutator.hook = () -> bound.getCredentialScope().withTables(null);
      assertThrows(QException.class, MobileDeviceAuthorization::captureCurrent);
      assertNull(SessionMutator.hook);
      bound.getCredentialScope().withTables(tables);
      MobileDeviceAuthorization.captureCurrent();

      // retained wrapper: grant added mid-check
      SessionMutator.hook = () -> bound.withPermission(MobilePermissions.ADMIN);
      assertThrows(QException.class, MobileDeviceAuthorization::captureCurrent);
      assertNull(SessionMutator.hook);
      bound.getPermissions().remove(MobilePermissions.ADMIN);

      // retained wrapper: context session replaced mid-check
      QSession other = new QSession().withUser(bound.getUser());
      QContext.init(instance, bound);
      SessionMutator.hook = () -> QContext.setQSession(other);
      assertThrows(QException.class, MobileDeviceAuthorization::captureCurrent);
      assertNull(SessionMutator.hook);

      // first capture: ceiling widened mid-check is not wrapped
      QContext.init(instance, scanner);
      SessionMutator.hook = () -> scanner.getCredentialScope().withTables(null);
      assertThrows(QException.class, MobileDeviceAuthorization::captureCurrent);
      assertNull(SessionMutator.hook);
      assertSame(scanner, QContext.getQSession());
   }



   /***************************************************************************
    ** Security keys compare as sets: repeats and order are not authority changes, new values are.
    ***************************************************************************/
   @Test
   void securityKeysCompareAsSets() throws Exception
   {
      String id = approvedDevice();
      scanner.withSecurityKeyValue("tenant", "t1").withSecurityKeyValue("tenant", "t2");
      bind(id);
      QSession bound = QContext.getQSession();
      List<java.io.Serializable> original = new ArrayList<>(bound.getSecurityKeyValues().get("tenant"));

      bound.withSecurityKeyValue("tenant", "t1");
      bound.withSecurityKeyValue("tenant", "t1");
      assertTrue(MobileDeviceAuthorization.captureCurrent().isPresent());
      bound.getSecurityKeyValues().put("tenant", new ArrayList<>(List.of("t2", "t1")));
      assertTrue(MobileDeviceAuthorization.captureCurrent().isPresent());
      assertSame(bound, QContext.getQSession());

      bound.withSecurityKeyValue("tenant", "t3");
      assertThrows(QException.class, MobileDeviceAuthorization::captureCurrent);
      bound.getSecurityKeyValues().put("tenant", new ArrayList<>(List.of("t1", "t3")));
      assertThrows(QException.class, MobileDeviceAuthorization::captureCurrent);
      bound.getSecurityKeyValues().put("tenant", new ArrayList<>(original));
      bound.withSecurityKeyValue("other", "x");
      assertThrows(QException.class, MobileDeviceAuthorization::captureCurrent);
      bound.getSecurityKeyValues().remove("other");
      assertTrue(MobileDeviceAuthorization.captureCurrent().isPresent());
      bound.setUser(new QUser().withIdReference("someoneElse"));
      assertThrows(QException.class, MobileDeviceAuthorization::captureCurrent);
   }



   /***************************************************************************
    ** Mutable Serializable key/variant values cannot be proven unchanged, so they fail closed.
    ***************************************************************************/
   @Test
   void mutableSessionValuesFailClosed() throws Exception
   {
      String id = approvedDevice();
      scanner.withSecurityKeyValue("tenant", new java.util.ArrayList<>(java.util.List.of("a")));
      bind(id);
      assertThrows(QException.class, MobileDeviceAuthorization::captureCurrent);
   }



   /***************************************************************************
    ** Apply a change (must fail closed, wrapper kept), then restore (must pass again).
    ***************************************************************************/
   private void assertUnchangedAfterRestore(QSession bound, Runnable change, Runnable restore) throws Exception
   {
      change.run();
      assertThrows(QException.class, MobileDeviceAuthorization::captureCurrent);
      assertSame(bound, QContext.getQSession());
      restore.run();
      assertTrue(MobileDeviceAuthorization.captureCurrent().isPresent());
      assertSame(bound, QContext.getQSession());
   }



   /***************************************************************************
    ** Identical transport retry inserts once; physical rescans get distinct IDs.
    ***************************************************************************/
   @Test
   void captureIsIdempotentAndServerStampsIdentity() throws Exception
   {
      String id = approvedDevice();
      bind(id);
      Map<String, Serializable> input = scan();
      input.put("userId", "forged");
      input.put("deviceId", "forged");
      QRecord first = MobileService.capture(input);
      QRecord retry = MobileService.capture(input);
      assertEquals(first.getValueString("id"), retry.getValueString("id"));
      assertEquals("scanner", first.getValueString("userId"));
      assertEquals(id, first.getValueString("deviceId"));
      assertEquals("00001234", first.getValueString("barcode"));
      assertNotNull(first.getValue("receivedAt"));
      input.put("barcode", "another");
      assertThrows(QException.class, () -> MobileService.capture(input));
      input.put("eventId", UUID.randomUUID().toString());
      assertNotEquals(first.getValueString("id"), MobileService.capture(input).getValueString("id"));
      try(Connection connection = DriverManager.getConnection(jdbcUrl, dbUser, dbPassword))
      {
         var result = connection.createStatement().executeQuery(q("SELECT COUNT(*) FROM mobileScan"));
         assertTrue(result.next());
         assertEquals(2, result.getInt(1));
      }
   }



   /***************************************************************************
    ** Same text in different symbologies is distinct; retries bind the exact type.
    ***************************************************************************/
   @Test
   void scanTypesArePreservedAndChangedRetryTypesAreRejected() throws Exception
   {
      bind(approvedDevice());
      Map<String, Serializable> input = scan();
      QRecord linear = MobileService.capture(input);
      assertThrows(QException.class, () -> MobileService.capture(input, "anotherProcess"));
      input.put("symbology", "QR_CODE");
      assertThrows(QException.class, () -> MobileService.capture(input));
      input.put("eventId", UUID.randomUUID().toString());
      QRecord matrix = MobileService.capture(input);
      assertEquals(linear.getValueString("barcode"), matrix.getValueString("barcode"));
      assertEquals("CODE128", linear.getValueString("symbology"));
      assertEquals("QR_CODE", matrix.getValueString("symbology"));
      assertNotEquals(linear.getValueString("id"), matrix.getValueString("id"));
      input.put("eventId", UUID.randomUUID().toString());
      assertEquals("anotherProcess", MobileService.capture(input, "anotherProcess").getValueString("processName"));
   }



   /***************************************************************************
    ** Legacy NULLs normalize without assigning a new claimed decoder on retry.
    ***************************************************************************/
   @Test
   void missingTypesAndHistoricalNullsRemainExplicitAndIdempotent() throws Exception
   {
      bind(approvedDevice());
      Map<String, Serializable> input = scan();
      input.remove("symbology");
      input.remove("scanSource");
      QRecord saved = MobileService.capture(input);
      assertEquals("UNKNOWN", saved.getValueString("symbology"));
      assertEquals("UNKNOWN", saved.getValueString("scanSource"));
      try(Connection connection = DriverManager.getConnection(jdbcUrl, dbUser, dbPassword);
         var statement = connection.prepareStatement(q("UPDATE mobileScan SET symbology = NULL, scanSource = NULL WHERE id = ?")))
      {
         statement.setString(1, saved.getValueString("id"));
         assertEquals(1, statement.executeUpdate());
      }
      QRecord retry = MobileService.capture(input);
      assertEquals(saved.getValueString("id"), retry.getValueString("id"));
      assertEquals("UNKNOWN", retry.getValueString("symbology"));
      input.put("symbology", "CODE128");
      assertThrows(QException.class, () -> MobileService.capture(input));
      input.put("eventId", UUID.randomUUID().toString());
      input.remove("symbology");
      input.put("scanSource", "manual");
      assertEquals("MANUAL", MobileService.capture(input).getValueString("symbology"));
      input.put("symbology", "MANUAL");
      assertEquals("MANUAL", MobileService.capture(input).getValueString("symbology"));
   }



   /***************************************************************************
    ** Ordinary process state cannot reuse the preceding event's decoder type.
    ***************************************************************************/
   @Test
   void processCaptureConsumesRawFieldsAndReplacesForgedContext() throws Exception
   {
      String device = approvedDevice();
      bind(device);
      RunBackendStepInput input = new RunBackendStepInput().withProcessName(MobileScannersQBitProducer.CAPTURE).withValues(scan());
      Map<String, Serializable> first = MobileScannerActions.capture(input);
      assertEquals("CODE128", first.get("symbology"));
      assertFalse(input.getValues().containsKey("symbology"));
      assertFalse(input.getValues().containsKey("barcode"));
      input.addValue("scanContext", new HashMap<>(Map.of("symbology", "QR_CODE", "userId", "forged-user", "deviceId", "forged-device")));
      input.addValue("scanSaved", true);
      input.addValue("acknowledgedEventId", first.get("eventId"));
      input.addValue("barcode", "00001234");
      input.addValue("eventId", UUID.randomUUID().toString());
      input.addValue("capturedAt", "2026-11-01T12:00:00Z");
      Map<String, Serializable> legacy = MobileScannerActions.capture(input);
      assertEquals("UNKNOWN", legacy.get("symbology"));
      assertEquals("UNKNOWN", legacy.get("scanSource"));
      assertEquals("scanner", legacy.get("userId"));
      assertEquals(device, legacy.get("deviceId"));
      assertFalse(input.getValues().containsKey("scanContext"));
      input.addValue("barcode", legacy.get("barcode"));
      input.addValue("eventId", legacy.get("eventId"));
      input.addValue("capturedAt", legacy.get("capturedAt"));
      input.addValue("symbology", "QR_CODE");
      assertThrows(QException.class, () -> MobileScannerActions.capture(input));
      assertFalse(input.getValues().containsKey("symbology"), "A rejected event must not contaminate the following submission.");
   }



   /***************************************************************************
    ** Exact SDK bytes, including NUL and high bytes, persist and return unchanged.
    ***************************************************************************/
   @Test
   void rawBytesAndAimIdentifierRoundTripExactlyAndBindRetries() throws Exception
   {
      bind(approvedDevice());
      byte[] raw = new byte[] { 0, 'A', 0, (byte) 0xFF, (byte) 0x80, 0x1D, '0', '0' };
      String encoded = Base64.getEncoder().encodeToString(raw);
      Map<String, Serializable> input = scan();
      input.put("barcode", "00001234");
      input.put("aimIdentifier", "]C0");
      input.put("rawDataBase64", encoded);
      QRecord saved = MobileService.capture(input);
      assertEquals("00001234", saved.getValueString("barcode"));
      assertEquals("]C0", saved.getValueString("aimIdentifier"));
      QRecord stored = MobileService.get(MobileScannersQBitProducer.SCAN, saved.getValueString("id"));
      assertEquals(encoded, stored.getValueString("rawDataBase64"));
      assertTrue(java.util.Arrays.equals(raw, Base64.getDecoder().decode(stored.getValueString("rawDataBase64"))));
      assertEquals(saved.getValueString("id"), MobileService.capture(input).getValueString("id"), "Exact retry returns the same row.");

      Map<String, Serializable> changedBytes = new HashMap<>(input);
      changedBytes.put("rawDataBase64", Base64.getEncoder().encodeToString(new byte[] { 0, 'A', 0, (byte) 0xFE }));
      assertThrows(QException.class, () -> MobileService.capture(changedBytes));
      Map<String, Serializable> changedAim = new HashMap<>(input);
      changedAim.put("aimIdentifier", "]Q1");
      assertThrows(QException.class, () -> MobileService.capture(changedAim));
      Map<String, Serializable> absentAim = new HashMap<>(input);
      absentAim.remove("aimIdentifier");
      assertThrows(QException.class, () -> MobileService.capture(absentAim), "Absent versus present metadata must conflict.");
      Map<String, Serializable> absentRaw = new HashMap<>(input);
      absentRaw.remove("rawDataBase64");
      assertThrows(QException.class, () -> MobileService.capture(absentRaw), "Absent versus present metadata must conflict.");
      assertEquals(1, scanRows());

      Map<String, Serializable> legacy = scan();
      QRecord legacyRow = MobileService.capture(legacy);
      assertNull(legacyRow.getValueString("aimIdentifier"));
      assertNull(legacyRow.getValueString("rawDataBase64"));
      assertEquals(legacyRow.getValueString("id"), MobileService.capture(legacy).getValueString("id"));
      Map<String, Serializable> addedLater = new HashMap<>(legacy);
      addedLater.put("rawDataBase64", encoded);
      assertThrows(QException.class, () -> MobileService.capture(addedLater), "A historical NULL row cannot be retried with new metadata.");
      assertEquals(2, scanRows());
   }



   /***************************************************************************
    ** Present optional metadata must be well typed, canonical and bounded.
    ***************************************************************************/
   @Test
   void malformedAimAndRawMetadataAreRejectedWithoutSaving() throws Exception
   {
      bind(approvedDevice());
      Base64.Encoder encoder = Base64.getEncoder();
      List<Map<String, Serializable>> invalid = new ArrayList<>();
      for(String aim : new String[] { "", " ", "]C", "]C10", "C01", "]01", "]c!", "]C-", "]C0\n" })
      {
         invalid.add(Map.of("aimIdentifier", aim));
      }
      invalid.add(Map.of("aimIdentifier", 7));
      invalid.add(Map.of("aimIdentifier", true));
      for(String raw : new String[] { "", " ", "AEEA/4AdMDA", "AEEA/4AdMDA=\n", "AEEA_4AdMDA=", "AEEA/4AdMDA==", "AEF=", "!!!!", "QQ=", encoder.encodeToString(new byte[8193]) })
      {
         invalid.add(Map.of("rawDataBase64", raw));
      }
      invalid.add(Map.of("rawDataBase64", 12));
      invalid.add(Map.of("rawDataBase64", new byte[] { 1 }));
      invalid.add(Map.of("rawDataBase64", "A".repeat(MobileService.RAW_DATA_MAXIMUM_CHARACTERS + 1)));
      for(Map<String, Serializable> metadata : invalid)
      {
         Map<String, Serializable> input = scan();
         input.putAll(metadata);
         assertThrows(QException.class, () -> MobileService.capture(input), metadata.toString());
      }
      assertEquals(0, scanRows());
      Map<String, Serializable> boundary = scan();
      boundary.put("rawDataBase64", encoder.encodeToString(new byte[MobileService.RAW_DATA_MAXIMUM_BYTES]));
      assertEquals(encoder.encodeToString(new byte[MobileService.RAW_DATA_MAXIMUM_BYTES]), MobileService.capture(boundary).getValueString("rawDataBase64"));
      Map<String, Serializable> one = scan();
      one.put("rawDataBase64", encoder.encodeToString(new byte[] { 0 }));
      assertEquals("AA==", MobileService.capture(one).getValueString("rawDataBase64"));
   }



   /***************************************************************************
    ** Context omits missing keys, replaces forged values and never carries
    ** the previous event's metadata into the next event.
    ***************************************************************************/
   @Test
   void processContextCarriesOptionalMetadataOnlyForTheAcceptedEvent() throws Exception
   {
      bind(approvedDevice());
      String encoded = Base64.getEncoder().encodeToString(new byte[] { 0, (byte) 0xC3, 0x28 });
      RunBackendStepInput input = new RunBackendStepInput().withProcessName(MobileScannersQBitProducer.CAPTURE).withValues(scan());
      input.addValue("aimIdentifier", "]E0");
      input.addValue("rawDataBase64", encoded);
      Map<String, Serializable> first = MobileScannerActions.capture(input);
      assertEquals("]E0", first.get("aimIdentifier"));
      assertEquals(encoded, first.get("rawDataBase64"));
      assertFalse(input.getValues().containsKey("aimIdentifier"));
      assertFalse(input.getValues().containsKey("rawDataBase64"));

      input.addValue("scanContext", new HashMap<>(Map.of("aimIdentifier", "]Q1", "rawDataBase64", "Zm9yZ2Vk")));
      input.addValue("scanSaved", true);
      input.addValue("acknowledgedEventId", first.get("eventId"));
      input.addValue("barcode", "00001234");
      input.addValue("eventId", UUID.randomUUID().toString());
      input.addValue("capturedAt", "2026-11-01T12:00:00Z");
      Map<String, Serializable> legacy = MobileScannerActions.capture(input);
      assertFalse(legacy.containsKey("aimIdentifier"), "Missing optional keys are omitted, not null or inherited.");
      assertFalse(legacy.containsKey("rawDataBase64"), "Missing optional keys are omitted, not null or inherited.");
      assertEquals("scanner", legacy.get("userId"));

      input.addValue("scanContext", new HashMap<>(legacy));
      input.addValue("scanSaved", true);
      input.addValue("acknowledgedEventId", legacy.get("eventId"));
      input.addValue("barcode", "00001234");
      input.addValue("eventId", UUID.randomUUID().toString());
      input.addValue("capturedAt", "2026-11-01T12:00:00Z");
      input.addValue("rawDataBase64", "not base64!");
      assertThrows(QException.class, () -> MobileScannerActions.capture(input));
      assertFalse(input.getValues().containsKey("rawDataBase64"), "A rejected event must not contaminate the following submission.");
      assertFalse(input.getValues().containsKey("aimIdentifier"));
   }



   /***************************************************************************
    ** Count persisted scans through JDBC, outside the guarded QQQ actions.
    ***************************************************************************/
   private int scanRows() throws Exception
   {
      try(Connection connection = DriverManager.getConnection(jdbcUrl, dbUser, dbPassword);
         var statement = connection.createStatement(); var rows = statement.executeQuery(q("SELECT COUNT(*) FROM mobileScan")))
      {
         assertTrue(rows.next());
         return rows.getInt(1);
      }
   }



   /***************************************************************************
    ** Pre-context saved state must be reopened rather than reuse stale input.
    ***************************************************************************/
   @Test
   void preContextProcessStateRequiresRestartWithoutSaving() throws Exception
   {
      bind(approvedDevice());
      RunBackendStepInput input = new RunBackendStepInput().withProcessName(MobileScannersQBitProducer.CAPTURE).withValues(scan());
      input.addValue("scanSaved", true);
      input.addValue("acknowledgedEventId", UUID.randomUUID().toString());
      input.addValue("symbology", "QR_CODE");
      assertTrue(assertThrows(QException.class, () -> MobileScannerActions.capture(input)).getMessage().contains("Restart the scanner process"));
      assertThrows(QException.class, () -> MobileScannerActions.capture(input));
      try(Connection connection = DriverManager.getConnection(jdbcUrl, dbUser, dbPassword);
         var statement = connection.createStatement(); var rows = statement.executeQuery(q("SELECT COUNT(*) FROM mobileScan")))
      {
         assertTrue(rows.next());
         assertEquals(0, rows.getInt(1));
      }
   }



   /***************************************************************************
    ** Application attribution is registered backend configuration, not user input.
    ***************************************************************************/
   @Test
   void hostApplicationContextRejectsUnknownAppsAndCrossAppRetries() throws Exception
   {
      bind(approvedDevice());
      instance.addApp(new QAppMetaData().withName("hostScanner"));
      Map<String, Serializable> submitted = scan();
      submitted.put("appId", "forged-client-app");
      RunBackendStepInput input = new RunBackendStepInput().withProcessName(MobileScannersQBitProducer.CAPTURE).withValues(new HashMap<>(submitted));
      assertThrows(QException.class, () -> MobileScannerActions.capture(input, "unregistered-app"));
      Map<String, Serializable> accepted = MobileScannerActions.capture(input, "hostScanner");
      assertEquals("hostScanner", accepted.get("appId"));
      input.setValues(new HashMap<>(submitted));
      assertEquals(accepted.get("scanId"), MobileScannerActions.capture(input, "hostScanner").get("scanId"));
      input.setValues(new HashMap<>(submitted));
      assertThrows(QException.class, () -> MobileScannerActions.capture(input, MobileScannersQBitProducer.APP));
   }



   /***************************************************************************
    ** Client values cannot fabricate a trusted device session.
    ***************************************************************************/
   @Test
   void rawWritesAndCredentialReadsAreDenied() throws Exception
   {
      Map<String, Object> enrollment = enroll();
      String id = (String) enrollment.get("deviceId");
      QContext.init(instance, admin);
      InsertInput insert = new InsertInput().withTableName(MobileScannersQBitProducer.SCAN).withRecord(new QRecord().withValue("id", "forged"));
      assertThrows(QException.class, () -> new InsertAction().execute(insert));
      GetInput get = new GetInput();
      get.setTableName(MobileScannersQBitProducer.CREDENTIAL);
      get.setPrimaryKey(id);
      get.setShouldOmitHiddenFields(false);
      assertThrows(QException.class, () -> new GetAction().execute(get));
      QContext.init(instance, scanner.withValue("mobile.scanners.verifiedDevice", id));
      assertThrows(QException.class, () -> MobileService.capture(scan()));
      assertThrows(MobileService.EnrollmentConflictException.class, () -> MobileService.enroll(Map.of("installationId", id)));
   }



   /***************************************************************************
    ** QQQ's capture/handoff keeps trusted identity without leaking to sessions.
    ***************************************************************************/
   @Test
   void deviceBindingSurvivesWorkerHandoff() throws Exception
   {
      String id = approvedDevice();
      bind(id);
      var context = QContext.capture();
      MobilePermissions.REQUEST_DEVICE.remove();
      String savedDevice = CompletableFuture.supplyAsync(() ->
      {
         QContext.init(context);
         try
         {
            PermissionsHelper.checkProcessPermissionThrowing(new RunProcessInput().withProcessName(MobileScannersQBitProducer.CAPTURE), MobileScannersQBitProducer.CAPTURE);
            return MobileService.capture(scan()).getValueString("deviceId");
         }
         catch(Exception e)
         {
            throw new IllegalStateException(e);
         }
         finally
         {
            QContext.clear();
         }
      }).get();
      assertEquals(id, savedDevice);
      QContext.init(instance, scanner);
      assertThrows(QException.class, () -> MobileService.capture(scan()));
   }



   /***************************************************************************
    ** Separate worker requests contend on the durable primary key, not a JVM lock.
    ***************************************************************************/
   @Test
   void concurrentRetriesPersistExactlyOnce() throws Exception
   {
      String id = approvedDevice();
      bind(id);
      var context = QContext.capture();
      var payload = scan();
      java.util.List<CompletableFuture<String>> futures = new java.util.ArrayList<>();
      for(int i = 0; i < 4; i++)
      {
         futures.add(CompletableFuture.supplyAsync(() ->
         {
            QContext.init(context);
            try
            {
               return MobileService.capture(payload).getValueString("id");
            }
            catch(QException e)
            {
               throw new IllegalStateException(e);
            }
            finally
            {
               QContext.clear();
            }
         }));
      }
      String savedId = futures.getFirst().get();
      for(var future : futures)
      {
         assertEquals(savedId, future.get());
      }
      try(Connection connection = DriverManager.getConnection(jdbcUrl, dbUser, dbPassword))
      {
         var result = connection.createStatement().executeQuery(q("SELECT COUNT(*) FROM mobileScan"));
         assertTrue(result.next());
         assertEquals(1, result.getInt(1));
      }
   }



   /***************************************************************************
    ** Retry acknowledgment is scoped to the original authenticated user/device.
    ***************************************************************************/
   @Test
   void sameEventCannotBeReplayedAsAnotherUser() throws Exception
   {
      String id = approvedDevice();
      bind(id);
      Map<String, Serializable> payload = scan();
      MobileService.capture(payload);
      QSession secondUser = new QSession().withUser(new QUser().withIdReference("other-scanner")).withPermission(MobilePermissions.SCAN);
      QContext.init(instance, secondUser);
      bind(id);
      assertThrows(QException.class, () -> MobileService.capture(payload));
      payload.put("eventId", UUID.randomUUID().toString());
      assertEquals("other-scanner", MobileService.capture(payload).getValueString("userId"));
      assertFalse(secondUser instanceof VerifiedDeviceSession);
      assertFalse(scanner instanceof VerifiedDeviceSession);
   }



   /***************************************************************************
    ** A credential-only interrupted enrollment has an explicit recovery response.
    ***************************************************************************/
   @Test
   void interruptedEnrollmentRequiresNewInstallationIdentity() throws Exception
   {
      String id = UUID.randomUUID().toString();
      try(Connection connection = DriverManager.getConnection(jdbcUrl, dbUser, dbPassword))
      {
         var statement = connection.prepareStatement(q("INSERT INTO mobileDeviceCredential(id, tokenHash) VALUES (?, ?)"));
         statement.setString(1, id);
         statement.setString(2, "0".repeat(64));
         statement.executeUpdate();
      }
      assertThrows(MobileService.EnrollmentConflictException.class, () -> MobileService.enroll(Map.of("installationId", id)));
   }



   /***************************************************************************
    ** Enrollment records the installed software; heartbeats without versions,
    ** or with blank ones, leave it unchanged and scans copy it.
    ***************************************************************************/
   @Test
   void enrollmentStoresVersionsAndHeartbeatWithoutThemLeavesThemUnchanged() throws Exception
   {
      String device = approvedDevice(Map.of("osVersion", "14", "appVersion", "1.0.0"));
      QRecord enrolled = MobileService.get(MobileScannersQBitProducer.DEVICE, device);
      assertEquals("Zebra", enrolled.getValueString("manufacturer"));
      assertEquals("TC22", enrolled.getValueString("model"));
      assertEquals("14", enrolled.getValueString("osVersion"));
      assertEquals("1.0.0", enrolled.getValueString("appVersion"));
      bind(device);
      MobileSessionService.heartbeat(Map.of("foreground", true, "screenAvailable", false));
      MobileSessionService.heartbeat(new HashMap<>(Map.of("foreground", true, "screenAvailable", false, "appVersion", "", "osVersion", " ")));
      QRecord unchanged = MobileService.get(MobileScannersQBitProducer.DEVICE, device);
      for(String field : MobileService.DEVICE_INFO_FIELDS)
      {
         assertEquals(enrolled.getValueString(field), unchanged.getValueString(field), field);
      }
      QRecord scan = MobileService.capture(scan());
      assertEquals("1.0.0", scan.getValueString("appVersion"));
      assertEquals("14", scan.getValueString("osVersion"));
      assertEquals("Zebra", scan.getValueString("manufacturer"));
      assertEquals("TC22", scan.getValueString("model"));
   }



   /***************************************************************************
    ** An in-place app update reports its new version on the next heartbeat and
    ** every later scan carries it; earlier scans keep the version that made them.
    ***************************************************************************/
   @Test
   void heartbeatRefreshesDeviceVersionsForLaterScans() throws Exception
   {
      String device = approvedDevice(Map.of("osVersion", "14", "appVersion", "1.0.0"));
      bind(device);
      QRecord before = MobileService.capture(scan());
      assertEquals("1.0.0", before.getValueString("appVersion"));
      MobileSessionService.heartbeat(Map.of("foreground", true, "screenAvailable", false, "appVersion", "1.0.1", "osVersion", "15"));
      QRecord updated = MobileService.get(MobileScannersQBitProducer.DEVICE, device);
      assertEquals("1.0.1", updated.getValueString("appVersion"));
      assertEquals("15", updated.getValueString("osVersion"));
      assertEquals("Zebra", updated.getValueString("manufacturer"));
      assertEquals("TC22", updated.getValueString("model"));
      assertEquals("APPROVED", updated.getValueString("status"));
      QRecord after = MobileService.capture(scan());
      assertEquals("1.0.1", after.getValueString("appVersion"));
      assertEquals("15", after.getValueString("osVersion"));
      assertEquals("1.0.0", MobileService.get(MobileScannersQBitProducer.SCAN, before.getValueString("id")).getValueString("appVersion"));
      MobileSessionService.heartbeat(Map.of("foreground", true, "screenAvailable", false, "manufacturer", "Zebra Technologies", "model", "MC9400"));
      QRecord hardware = MobileService.get(MobileScannersQBitProducer.DEVICE, device);
      assertEquals("Zebra Technologies", hardware.getValueString("manufacturer"));
      assertEquals("MC9400", hardware.getValueString("model"));
      assertEquals("1.0.1", hardware.getValueString("appVersion"));
      assertEquals("MC9400", MobileService.capture(scan()).getValueString("model"));
   }



   /***************************************************************************
    ** Heartbeat versions obey the enrollment limits: strings of at most 200
    ** characters; anything else is a 400 and the device record is untouched.
    ***************************************************************************/
   @Test
   void heartbeatRejectsInvalidDeviceVersionsLikeEnrollment() throws Exception
   {
      String tooLong = "v".repeat(201);
      String longest = "v".repeat(200);
      assertThrows(QBadRequestException.class, () -> MobileService.enroll(Map.of("installationId", UUID.randomUUID().toString(), "appVersion", tooLong)));
      String device = approvedDevice(Map.of("osVersion", "14", "appVersion", "1.0.0"));
      bind(device);
      assertThrows(QBadRequestException.class, () -> MobileSessionService.heartbeat(Map.of("foreground", true, "screenAvailable", false, "appVersion", tooLong)));
      assertThrows(QBadRequestException.class, () -> MobileSessionService.heartbeat(Map.of("foreground", true, "screenAvailable", false, "osVersion", 15)));
      QRecord unchanged = MobileService.get(MobileScannersQBitProducer.DEVICE, device);
      assertEquals("1.0.0", unchanged.getValueString("appVersion"));
      assertEquals("14", unchanged.getValueString("osVersion"));
      assertEquals("1.0.0", MobileService.capture(scan()).getValueString("appVersion"));
      MobileSessionService.heartbeat(Map.of("foreground", true, "screenAvailable", false, "appVersion", longest));
      assertEquals(longest, MobileService.get(MobileScannersQBitProducer.DEVICE, device).getValueString("appVersion"));
      assertEquals(longest, MobileService.capture(scan()).getValueString("appVersion"));
   }



   /***************************************************************************
    ** A realistic installation, with no hardware identifier requirement.
    ***************************************************************************/
   private Map<String, Object> enroll() throws QException
   {
      return MobileService.enroll(Map.of("installationId", UUID.randomUUID().toString(), "displayName", "Test TC22", "manufacturer", "Zebra", "model", "TC22"));
   }



   /***************************************************************************
    ** Record-screen launches prefill the selected device without applying early.
    ***************************************************************************/
   @Test
   void recordLaunchPrefillsDeviceBeforeConfirmation() throws Exception
   {
      String id = (String) enroll().get("deviceId");
      QContext.init(instance, admin);
      var launched = new RunProcessAction().execute(new RunProcessInput().withProcessName(MobileScannersQBitProducer.APPROVE)
         .withValue("recordsParam", "recordIds").withValue("recordIds", id).withValue("tableName", MobileScannersQBitProducer.DEVICE));
      assertEquals(id, launched.getValue("deviceId"));
      assertEquals("PENDING", deviceStatus(id));
      RunProcessInput confirmed = new RunProcessInput().withProcessName(MobileScannersQBitProducer.APPROVE)
         .withProcessUUID(launched.getProcessUUID()).withStartAfterStep("input");
      confirmed.getValues().putAll(launched.getValues());
      new RunProcessAction().execute(confirmed);
      assertEquals("APPROVED", deviceStatus(id));
   }



   /***************************************************************************
    ** Bulk selection updates all reviewed devices and reports a visible result.
    ***************************************************************************/
   @Test
   void bulkApprovalAndRevocationApplyOnlyAfterConfirmation() throws Exception
   {
      String first = (String) enroll().get("deviceId");
      String second = (String) enroll().get("deviceId");
      String selection = first + "," + second;
      QContext.init(instance, admin);
      for(String process : java.util.List.of(MobileScannersQBitProducer.APPROVE, MobileScannersQBitProducer.REVOKE))
      {
         var launch = new RunProcessAction().execute(new RunProcessInput().withProcessName(process)
            .withValue("recordsParam", "recordIds").withValue("recordIds", selection).withValue("tableName", MobileScannersQBitProducer.DEVICE));
         assertEquals(selection, launch.getValue("deviceId"));
         assertTrue(launch.getValueString("selectionSummary").startsWith("2 device(s) selected:"));
         String before = process.equals(MobileScannersQBitProducer.APPROVE) ? "PENDING" : "APPROVED";
         assertEquals(before, deviceStatus(first));
         assertEquals(before, deviceStatus(second));
         var applied = confirmAdmin(process, launch);
         String after = process.equals(MobileScannersQBitProducer.APPROVE) ? "APPROVED" : "REVOKED";
         assertEquals(after, deviceStatus(first));
         assertEquals(after, deviceStatus(second));
         assertEquals(2, applied.getValue("processedDeviceCount"));
         assertEquals(process.equals(MobileScannersQBitProducer.APPROVE) ? "2 devices approved." : "2 devices revoked.", applied.getValue("result"));
      }
   }



   /***************************************************************************
    ** Scanner users cannot launch or resume an administrative selection.
    ***************************************************************************/
   @Test
   void selectedDeviceProcessesRequireAdminAtLaunchAndApply() throws Exception
   {
      String id = (String) enroll().get("deviceId");
      for(String process : java.util.List.of(MobileScannersQBitProducer.APPROVE, MobileScannersQBitProducer.REVOKE))
      {
         assertThrows(QException.class, () -> new RunProcessAction().execute(new RunProcessInput().withProcessName(process)
            .withValue("recordsParam", "recordIds").withValue("recordIds", id)));
         QContext.init(instance, admin);
         var launch = new RunProcessAction().execute(new RunProcessInput().withProcessName(process)
            .withValue("recordsParam", "recordIds").withValue("recordIds", id));
         QContext.init(instance, scanner);
         assertThrows(QException.class, () -> confirmAdmin(process, launch));
         assertEquals("PENDING", deviceStatus(id));
      }
   }



   /***************************************************************************
    ** Invalid bulk targets fail before changing any otherwise valid device.
    ***************************************************************************/
   @Test
   void invalidSelectionAndManualTargetsDoNotPartiallyApply() throws Exception
   {
      String id = (String) enroll().get("deviceId");
      QContext.init(instance, admin);
      String missing = UUID.randomUUID().toString();
      assertThrows(QException.class, () -> new RunProcessAction().execute(new RunProcessInput().withProcessName(MobileScannersQBitProducer.APPROVE)
         .withValue("recordsParam", "recordIds").withValue("recordIds", id + "," + missing)));
      assertThrows(QException.class, () -> new RunProcessAction().execute(new RunProcessInput().withProcessName(MobileScannersQBitProducer.APPROVE)
         .withValue("recordsParam", "unknownSelection").withValue("filterJSON", "{}")));
      assertThrows(QException.class, () -> new RunProcessAction().execute(new RunProcessInput().withProcessName(MobileScannersQBitProducer.APPROVE)
         .withValue("recordsParam", "recordIds").withValue("recordIds", id).withValue("tableName", MobileScannersQBitProducer.SCAN)));
      var launch = new RunProcessAction().execute(new RunProcessInput().withProcessName(MobileScannersQBitProducer.APPROVE));
      launch.addValue("deviceId", id + "," + missing);
      assertThrows(QException.class, () -> confirmAdmin(MobileScannersQBitProducer.APPROVE, launch));
      assertEquals("PENDING", deviceStatus(id));
   }



   /***************************************************************************
    ** Standalone administration retains manual device ID entry.
    ***************************************************************************/
   @Test
   void standaloneAdminProcessAcceptsManualDeviceId() throws Exception
   {
      String id = (String) enroll().get("deviceId");
      QContext.init(instance, admin);
      var launch = new RunProcessAction().execute(new RunProcessInput().withProcessName(MobileScannersQBitProducer.APPROVE));
      launch.addValue("deviceId", id);
      var applied = confirmAdmin(MobileScannersQBitProducer.APPROVE, launch);
      assertEquals("APPROVED", deviceStatus(id));
      assertEquals("1 device approved.", applied.getValue("result"));
   }



   /***************************************************************************
    ** Resume the real process state at the normal confirmation boundary.
    ***************************************************************************/
   private RunProcessOutput confirmAdmin(String process, RunProcessOutput launch) throws QException
   {
      RunProcessInput input = new RunProcessInput().withProcessName(process).withProcessUUID(launch.getProcessUUID()).withStartAfterStep("input");
      input.getValues().putAll(launch.getValues());
      return new RunProcessAction().execute(input);
   }



   /***************************************************************************
    ** Select-all snapshots are stable when records or submitted values change.
    ***************************************************************************/
   @Test
   void filterSelectionUsesReviewedSnapshotAndIgnoresSubmittedReplacement() throws Exception
   {
      String first = (String) enroll().get("deviceId");
      String second = (String) enroll().get("deviceId");
      QContext.init(instance, admin);
      var launch = new RunProcessAction().execute(new RunProcessInput().withProcessName(MobileScannersQBitProducer.APPROVE)
         .withValue("recordsParam", "filterJSON").withValue("filterJSON", "{}"));
      String later = (String) enroll().get("deviceId");
      launch.addValue("deviceId", later);
      launch.addValue("recordIds", later);
      var applied = confirmAdmin(MobileScannersQBitProducer.APPROVE, launch);
      assertEquals(2, applied.getValue("processedDeviceCount"));
      assertEquals("APPROVED", deviceStatus(first));
      assertEquals("APPROVED", deviceStatus(second));
      assertEquals("PENDING", deviceStatus(later));
   }



   /***************************************************************************
    ** First-N limits are preserved and an empty selection never becomes manual.
    ***************************************************************************/
   @Test
   void filteredFirstSelectionHonorsLimitAndRejectsEmptyOrMalformedFilters() throws Exception
   {
      enroll();
      enroll();
      QContext.init(instance, admin);
      var launch = new RunProcessAction().execute(new RunProcessInput().withProcessName(MobileScannersQBitProducer.APPROVE)
         .withValue("recordsParam", "filterJSON").withValue("filterJSON", "{\"limit\":1}"));
      assertEquals(1, launch.getRecords().size());
      assertEquals(1, confirmAdmin(MobileScannersQBitProducer.APPROVE, launch).getValue("processedDeviceCount"));
      for(String filter : java.util.List.of("{", "null", "{\"limit\":0}", "{\"criteria\":[{\"fieldName\":\"status\",\"operator\":\"EQUALS\",\"values\":[\"MISSING\"]}]}"))
      {
         assertThrows(QException.class, () -> new RunProcessAction().execute(new RunProcessInput().withProcessName(MobileScannersQBitProducer.APPROVE)
            .withValue("recordsParam", "filterJSON").withValue("filterJSON", filter)));
      }
   }



   /***************************************************************************
    ** Oversized select-all requests fail explicitly rather than truncate work.
    ***************************************************************************/
   @Test
   void filterSelectionOverLimitDoesNotApplyAnyDevice() throws Exception
   {
      String first = (String) enroll().get("deviceId");
      for(int i = 0; i < 100; i++)
      {
         enroll();
      }
      QContext.init(instance, admin);
      assertThrows(QException.class, () -> new RunProcessAction().execute(new RunProcessInput().withProcessName(MobileScannersQBitProducer.APPROVE)
         .withValue("recordsParam", "filterJSON").withValue("filterJSON", "{}")));
      assertEquals("PENDING", deviceStatus(first));
   }



   /***************************************************************************
    ** Read persisted status independently of process output.
    ***************************************************************************/
   private String deviceStatus(String id) throws Exception
   {
      try(Connection connection = DriverManager.getConnection(jdbcUrl, dbUser, dbPassword))
      {
         var statement = connection.prepareStatement(q("SELECT status FROM mobileDevice WHERE id = ?"));
         statement.setString(1, id);
         var rows = statement.executeQuery();
         assertTrue(rows.next());
         return rows.getString("status");
      }
   }



   /***************************************************************************
    ** Approve using an administrative user, then restore the scanner user.
    ***************************************************************************/
   private String approvedDevice() throws QException
   {
      return approvedDevice(Map.of());
   }



   /***************************************************************************
    ** Approve an enrollment that also reported its software versions.
    ***************************************************************************/
   private String approvedDevice(Map<String, Object> versions) throws QException
   {
      Map<String, Object> enrollment = new HashMap<>(Map.of("installationId", UUID.randomUUID().toString(), "displayName", "Test TC22", "manufacturer", "Zebra", "model", "TC22"));
      enrollment.putAll(versions);
      String id = (String) MobileService.enroll(enrollment).get("deviceId");
      QContext.init(instance, admin);
      MobileService.setApproval(id, true);
      QContext.init(instance, scanner);
      return id;
   }



   /***************************************************************************
    ** Simulate the already-verified HTTP header identity at the permission gate.
    ***************************************************************************/
   private void bind(String id) throws QException
   {
      MobilePermissions.REQUEST_DEVICE.set(id);
      PermissionsHelper.checkProcessPermissionThrowing(new RunProcessInput().withProcessName(MobileScannersQBitProducer.CAPTURE), MobileScannersQBitProducer.CAPTURE);
   }



   /***************************************************************************
    ** Server binding ignores forged identity and ending survives async handoff.
    ***************************************************************************/
   @Test
   void endedSessionBlocksCapturedWorkerEvenWithNoOpAuthenticationLogout() throws Exception
   {
      String device = approvedDevice();
      bind(device);
      var heartbeat = MobileSessionService.heartbeat(new HashMap<>(Map.of("foreground", true, "screenAvailable", true, "userId", "forged")));
      String sessionId = (String) heartbeat.get("sessionId");
      assertNotEquals(scanner.getUuid(), sessionId);
      assertEquals("scanner", MobileService.get(MobileScannersQBitProducer.SESSION, sessionId).getValueString("userId"));
      var worker = QContext.capture();
      QContext.init(instance, admin);
      MobileSessionService.end(sessionId, "Acceptance", true);
      assertEquals("ENDED", MobileService.get(MobileScannersQBitProducer.SESSION, sessionId).getValueString("status"));
      assertEquals("APPROVED", deviceStatus(device));
      QContext.init(worker);
      MobilePermissions.REQUEST_DEVICE.remove();
      assertThrows(QException.class, MobileSessionService::requireNotEnded);
      assertThrows(QException.class, () -> MobileService.capture(scan()));
      MobilePermissions.REQUEST_DEVICE.set(device);
      assertThrows(QException.class, () -> MobileSessionService.heartbeat(Map.of("foreground", true, "screenAvailable", true)));
   }



   /***************************************************************************
    ** A cookie cannot move to another device and private bindings stay unreadable.
    ***************************************************************************/
   @Test
   void sessionIdentityAndPrivateBindingAreProtected() throws Exception
   {
      String firstDevice = approvedDevice();
      bind(firstDevice);
      String sessionId = (String) MobileSessionService.heartbeat(Map.of("foreground", false, "screenAvailable", false)).get("sessionId");
      String otherDevice = (String) enroll().get("deviceId");
      assertThrows(QException.class, () -> MobileSessionService.observe(otherDevice));
      assertThrows(QException.class, () -> MobileSessionService.view(sessionId));
      QContext.init(instance, admin);
      GetInput read = new GetInput();
      read.setTableName(MobileScannersQBitProducer.SESSION_BINDING);
      read.setPrimaryKey(MobileService.hash(scanner.getUuid()));
      read.setShouldOmitHiddenFields(false);
      assertThrows(QException.class, () -> new GetAction().execute(read));
      assertEquals("Screen unavailable: Capture is unavailable", MobileSessionService.view(sessionId).status());
   }



   /***************************************************************************
    ** Background eligibility is opt-in and cannot retain a former mode's lease.
    ***************************************************************************/
   @Test
   void deviceScreenModeRequiresExplicitHeartbeatAndAdminDemand() throws Exception
   {
      String device = approvedDevice();
      bind(device);
      String session = (String) MobileSessionService.heartbeat(Map.of("foreground", false, "screenAvailable", true)).get("sessionId");
      assertEquals(false, MobileService.get(MobileScannersQBitProducer.SESSION, session).getValueBoolean("screenAvailable"));
      var deviceState = Map.<String, Object>of("foreground", false, "screenAvailable", true, "captureMode", "DEVICE_SCREEN");
      assertEquals(false, MobileSessionService.heartbeat(deviceState).containsKey("screenMirror"));
      assertThrows(QException.class, () -> MobileSessionService.view(session));
      QContext.init(instance, admin);
      assertEquals("Waiting for a consented device screen", MobileSessionService.view(session).status());
      QContext.init(instance, scanner);
      bind(device);
      var heartbeat = MobileSessionService.heartbeat(deviceState);
      assertEquals("DEVICE_SCREEN", ((Map<?, ?>) heartbeat.get("screenMirror")).get("captureMode"));
      assertThrows(QException.class, () -> MobileSessionService.heartbeat(Map.of("foreground", true, "screenAvailable", true, "captureMode", "INVALID")));
      assertEquals(false, MobileSessionService.heartbeat(Map.of("foreground", true, "screenAvailable", true)).containsKey("screenMirror"));
      assertEquals("APP_CONTENT", MobileService.get(MobileScannersQBitProducer.SESSION, session).getValueString("captureMode"));
      QContext.init(instance, admin);
      MobileSessionService.end(session, "Test", true);
      QContext.init(instance, scanner);
      assertThrows(QException.class, () ->
      {
         bind(device);
         MobileSessionService.heartbeat(deviceState);
      });
   }



   /***************************************************************************
    ** Ending a reviewed record does not affect a later or replacement selection.
    ***************************************************************************/
   @Test
   void endSessionProcessUsesStableSelection() throws Exception
   {
      String device = approvedDevice();
      bind(device);
      String first = MobileSessionService.observe(device).getValueString("id");
      QContext.init(instance, admin);
      var launch = new RunProcessAction().execute(new RunProcessInput().withProcessName(MobileScannersQBitProducer.SESSION_END)
         .withValue("recordsParam", "recordIds").withValue("recordIds", first).withValue("tableName", MobileScannersQBitProducer.SESSION));
      assertEquals("ACTIVE", MobileService.get(MobileScannersQBitProducer.SESSION, first).getValueString("status"));
      QSession secondLogin = scanner.clone();
      secondLogin.setUuid(UUID.randomUUID().toString());
      QContext.init(instance, secondLogin);
      String second = MobileSessionService.observe(device).getValueString("id");
      QContext.init(instance, admin);
      launch.addValue("sessionId", second);
      launch.addValue("reason", "Selected by administrator");
      var result = confirmAdmin(MobileScannersQBitProducer.SESSION_END, launch);
      assertEquals("1 session ended.", result.getValue("result"));
      assertEquals("ENDED", MobileService.get(MobileScannersQBitProducer.SESSION, first).getValueString("status"));
      assertEquals("ACTIVE", MobileService.get(MobileScannersQBitProducer.SESSION, second).getValueString("status"));
   }



   /***************************************************************************
    ** Failed second writes roll back credentials and earlier bulk approvals.
    ***************************************************************************/
   @Test
   void enrollmentAndBulkApprovalAreAtomic() throws Exception
   {
      String first = (String) enroll().get("deviceId");
      String duplicate = MobileService.get(MobileScannersQBitProducer.DEVICE, first).getValueString("shortName");
      String attempted = UUID.randomUUID().toString();
      assertThrows(QException.class, () -> MobileService.enroll(Map.of("installationId", attempted, "shortName", duplicate)));
      assertEquals(null, MobileService.get(MobileScannersQBitProducer.CREDENTIAL, attempted));
      assertEquals(null, MobileService.get(MobileScannersQBitProducer.DEVICE, attempted));
      QContext.init(instance, admin);
      assertThrows(QException.class, () -> MobileService.setApproval(java.util.List.of(first, UUID.randomUUID().toString()), true));
      assertEquals("PENDING", deviceStatus(first));
   }



   /***************************************************************************
    ** Native edits cannot smuggle approval, identity or telemetry changes.
    ***************************************************************************/
   @Test
   void profileEditHasStrictAllowlistAndCanonicalUniqueNames() throws Exception
   {
      String first = (String) enroll().get("deviceId");
      String second = (String) enroll().get("deviceId");
      QContext.init(instance, admin);
      var update = new UpdateAction();
      var valid = new QRecord().withValue("id", first).withValue("shortName", " Dock-01 ").withValue("description", "Receiving")
         .withValue("status", "PENDING");
      var saved = update.execute(new UpdateInput()
         .withTableName(MobileScannersQBitProducer.DEVICE).withRecord(valid));
      assertTrue(saved.getRecords().getFirst().getErrors() == null || saved.getRecords().getFirst().getErrors().isEmpty());
      assertEquals("dock-01", MobileService.get(MobileScannersQBitProducer.DEVICE, first).getValueString("shortName"));
      assertFalse(valid.getValues().containsKey("status"));
      assertThrows(QException.class, () -> update.execute(new UpdateInput()
         .withTableName(MobileScannersQBitProducer.DEVICE).withRecord(new QRecord().withValue("id", first).withValue("status", "APPROVED"))));
      var duplicate = update.execute(new UpdateInput()
         .withTableName(MobileScannersQBitProducer.DEVICE).withRecord(new QRecord().withValue("id", second).withValue("shortName", "DOCK-01")));
      assertFalse(duplicate.getRecords().getFirst().getErrors().isEmpty());
      assertEquals("PENDING", deviceStatus(first));
   }



   /***************************************************************************
    ** Location is optional and online filtering expires before backend queries.
    ***************************************************************************/
   @Test
   void locationValidationAndQueryableOnlineFreshness() throws Exception
   {
      String device = approvedDevice();
      bind(device);
      var location = Map.of("latitude", 38.6, "longitude", -90.2, "accuracyMeters", 12.5, "capturedAt", "2026-10-30T12:00:00Z");
      MobileSessionService.heartbeat(Map.of("foreground", true, "screenAvailable", false, "locationStatus", "AVAILABLE", "location", location));
      assertEquals("AVAILABLE", MobileService.get(MobileScannersQBitProducer.DEVICE, device).getValueString("locationStatus"));
      assertNotNull(MobileService.get(MobileScannersQBitProducer.DEVICE, device).getValueInstant("locationReceivedAt"));
      assertThrows(QException.class, () -> MobileSessionService.heartbeat(Map.of("foreground", false, "screenAvailable", false, "locationStatus", "AVAILABLE", "location", location)));
      MobileSessionService.heartbeat(Map.of("foreground", true, "screenAvailable", false, "locationStatus", "PERMISSION_DENIED"));
      assertNotNull(MobileService.get(MobileScannersQBitProducer.DEVICE, device).getValue("latitude"));
      QContext.init(instance, admin);
      var selected = new QueryInput().withTableName(MobileScannersQBitProducer.DEVICE)
         .withFieldNamesToInclude(java.util.Set.of("id", "online"));
      assertEquals(true, new QueryAction().execute(selected).getRecords().getFirst().getValueBoolean("online"));
      try(Connection connection = DriverManager.getConnection(jdbcUrl, dbUser, dbPassword))
      {
         connection.createStatement().executeUpdate(q("UPDATE mobileDevice SET lastSeenAt = TIMESTAMP WITH TIME ZONE '2000-01-01 00:00:00+00:00'"));
      }
      QContext.init(instance, admin);
      var query = new QueryInput().withTableName(MobileScannersQBitProducer.DEVICE)
         .withFilter(new QQueryFilter()
            .withCriteria("online", QCriteriaOperator.EQUALS, true));
      assertEquals(0, new QueryAction().execute(query).getRecords().size());
   }



   /***************************************************************************
    ** Device possession does not grant scanning/session permissions to a user.
    ***************************************************************************/
   @Test
   void sessionTelemetryRequiresScanPermission() throws Exception
   {
      String device = approvedDevice();
      bind(device);
      QSession unauthorized = new QSession().withUser(new QUser().withIdReference("scanner"));
      unauthorized.setUuid(scanner.getUuid());
      QContext.init(instance, unauthorized);
      assertThrows(QException.class, () -> MobileSessionService.observe(device));
      assertThrows(QException.class, () -> MobileSessionService.upload(Map.of()));
      assertThrows(QException.class, () -> MobileSessionService.heartbeat(Map.of("foreground", true, "screenAvailable", false)));
   }



   /***************************************************************************
    ** Captured administrator identity cannot mutate approvals after termination.
    ***************************************************************************/
   @Test
   void endedAdministratorCannotApproveFromCapturedWorker() throws Exception
   {
      String device = approvedDevice();
      QContext.init(instance, admin);
      String adminSession = MobileSessionService.observe(device).getValueString("id");
      var worker = QContext.capture();
      MobileSessionService.end(adminSession, "ADMINISTRATOR", true);
      QContext.init(worker);
      assertThrows(QException.class, () -> MobileService.setApproval(device, false));
      assertThrows(QException.class, () -> MobileSessionService.endAll(java.util.List.of(adminSession), "Again"));
      assertEquals("APPROVED", deviceStatus(device));
   }



   /***************************************************************************
    ** Reapplying the migration repairs old failed enrollments without token reset.
    ***************************************************************************/
   @Test
   void migrationRemovesOnlyOrphanedCredentials() throws Exception
   {
      org.junit.jupiter.api.Assumptions.assumeFalse(pg, "H2 upgrade-history migration; the PostgreSQL schema is a fresh install only");
      Map<String, Object> valid = enroll();
      String orphan = UUID.randomUUID().toString();
      MobileService.insert(MobileScannersQBitProducer.CREDENTIAL, new QRecord().withValue("id", orphan).withValue("tokenHash", MobileService.hash("never-returned")));
      try(Connection connection = DriverManager.getConnection(jdbcUrl, dbUser, dbPassword))
      {
         String schema = new String(getClass().getResourceAsStream(schemaResource).readAllBytes(), StandardCharsets.UTF_8);
         for(String statement : schema.split(";"))
         {
            if(!statement.isBlank())
            {
               connection.createStatement().execute(statement);
            }
         }
      }
      assertEquals(null, MobileService.get(MobileScannersQBitProducer.CREDENTIAL, orphan));
      assertNotNull(MobileService.authenticateDevice((String) valid.get("deviceId"), (String) valid.get("deviceToken")));
      assertNotNull(MobileService.enroll(Map.of("installationId", orphan)).get("deviceToken"));
   }



   /***************************************************************************
    ** Shared UUID prefixes and partially applied migrations preserve identities.
    ***************************************************************************/
   @Test
   void generatedNamesAndMigrationSurvivePrefixCollisions() throws Exception
   {
      org.junit.jupiter.api.Assumptions.assumeFalse(pg, "H2 upgrade-history migration; the PostgreSQL schema is a fresh install only");
      String firstId = "12345678-1234-4234-8234-123400000001";
      String secondId = "12345678-1234-4234-8234-123400000002";
      Map<String, Object> first = MobileService.enroll(Map.of("installationId", firstId));
      Map<String, Object> second = MobileService.enroll(Map.of("installationId", secondId));
      assertNotEquals(first.get("shortName"), second.get("shortName"));
      Map<String, Object> custom = MobileService.enroll(Map.of("installationId", UUID.randomUUID().toString(), "shortName", "scanner-1"));
      try(Connection connection = DriverManager.getConnection(jdbcUrl, dbUser, dbPassword); var sql = connection.createStatement())
      {
         sql.execute(q("DROP INDEX mobileDevice_shortName"));
         try(var ps = connection.prepareStatement(q("UPDATE mobileDevice SET shortName = 'scanner-123456781234423482341234' WHERE id IN (?, ?)")))
         {
            ps.setString(1, firstId);
            ps.setString(2, secondId);
            ps.executeUpdate();
         }
         String schema = new String(getClass().getResourceAsStream(schemaResource).readAllBytes(), StandardCharsets.UTF_8);
         for(int pass = 0; pass < 2; pass++)
         {
            for(String statement : schema.split(";"))
            {
               if(!statement.isBlank())
               {
                  sql.execute(statement);
               }
            }
         }
      }
      assertEquals("scanner-1", MobileService.get(MobileScannersQBitProducer.DEVICE, (String) custom.get("deviceId")).getValueString("shortName"));
      assertNotEquals(MobileService.get(MobileScannersQBitProducer.DEVICE, firstId).getValueString("shortName"),
         MobileService.get(MobileScannersQBitProducer.DEVICE, secondId).getValueString("shortName"));
      assertNotNull(MobileService.authenticateDevice(firstId, (String) first.get("deviceToken")));
      assertNotNull(MobileService.authenticateDevice(secondId, (String) second.get("deviceToken")));
   }



   /***************************************************************************
    ** QQQ binds UTC wall-clock timestamps, independent of the host timezone.
    ***************************************************************************/
   @Test
   void timestampRoundTripsOutsideUtcAndPresenceExpires() throws Exception
   {
      org.junit.jupiter.api.Assumptions.assumeFalse(pg, "changes the JVM default zone; a PostgreSQL deployment must run a UTC JVM (the owner PostgreSQL qualifiers require it) and the host refuses to start otherwise");
      java.util.TimeZone previous = java.util.TimeZone.getDefault();
      try
      {
         java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/Chicago"));
         setup();
         String device = approvedDevice();
         bind(device);
         java.time.Instant captured = java.time.Instant.parse("2026-10-30T12:34:56.123Z");
         MobileSessionService.heartbeat(Map.of("foreground", true, "screenAvailable", false, "locationStatus", "AVAILABLE",
            "location", Map.of("latitude", 10.125, "longitude", 20.25, "accuracyMeters", 7, "capturedAt", captured.toString())));
         QRecord record = MobileService.get(MobileScannersQBitProducer.DEVICE, device);
         assertEquals(captured, record.getValueInstant("locationCapturedAt"));
         assertTrue(java.time.Duration.between(record.getValueInstant("lastSeenAt"), java.time.Instant.now()).abs().getSeconds() < 2);
         try(Connection connection = DriverManager.getConnection(jdbcUrl, dbUser, dbPassword))
         {
            connection.createStatement().executeUpdate(q("UPDATE mobileDevice SET lastSeenAt = TIMESTAMP '2000-01-01 00:00:00'"));
         }
         assertEquals(false, MobileService.get(MobileScannersQBitProducer.DEVICE, device).getValueBoolean("online"));
      }
      finally
      {
         java.util.TimeZone.setDefault(previous);
      }
   }



   /***************************************************************************
    ** Every table the producer declares carries the two standard dates.
    ***************************************************************************/
   @Test
   void everyDeclaredTableHasStandardDates()
   {
      assertFalse(instance.getTables().isEmpty());
      for(var table : instance.getTables().values())
      {
         var created = table.getField("createDate");
         var modified = table.getField("modifyDate");
         assertEquals(com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType.DATE_TIME, created.getType(), table.getName());
         assertEquals(com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType.DATE_TIME, modified.getType(), table.getName());
         assertFalse(created.getIsEditable(), table.getName());
         assertFalse(modified.getIsEditable(), table.getName());
         assertTrue(created.getBehaviors().contains(com.kingsrook.qqq.backend.core.model.metadata.fields.DynamicDefaultValueBehavior.CREATE_DATE), table.getName());
         assertTrue(modified.getBehaviors().contains(com.kingsrook.qqq.backend.core.model.metadata.fields.DynamicDefaultValueBehavior.MODIFY_DATE), table.getName());
      }
   }



   /***************************************************************************
    ** The shipped schema creates both columns on every declared table.
    ***************************************************************************/
   @Test
   void shippedSchemaHasStandardDateColumns() throws Exception
   {
      try(Connection connection = DriverManager.getConnection(jdbcUrl, dbUser, dbPassword))
      {
         for(String table : instance.getTables().keySet())
         {
            connection.createStatement().executeQuery(q(String.join("", List.of("SELECT createDate, modifyDate FROM ", table, " WHERE 1 = 0")))).close();
         }
      }
   }



   /***************************************************************************
    ** The QBit's own writes (enrollment, approval, session, heartbeat, scan) all go through QQQ's
    ** insert and update actions: inserts set both dates, updates move modifyDate and keep createDate.
    ***************************************************************************/
   @Test
   void qbitWritePathsMaintainStandardDates() throws Exception
   {
      String device = approvedDevice();
      java.time.Instant deviceCreated = date("mobileDevice", "createDate", device);
      java.time.Instant deviceModified = date("mobileDevice", "modifyDate", device);
      assertNotNull(deviceCreated);
      assertNotNull(date("mobileDeviceCredential", "createDate", device));
      assertNotNull(date("mobileDeviceCredential", "modifyDate", device));
      assertFalse(deviceModified.isBefore(deviceCreated));

      Thread.sleep(50);
      bind(device);
      String sessionId = (String) MobileSessionService.heartbeat(Map.of("foreground", true, "screenAvailable", false)).get("sessionId");
      java.time.Instant sessionCreated = date("mobileSession", "createDate", sessionId);
      java.time.Instant sessionModified = date("mobileSession", "modifyDate", sessionId);
      assertNotNull(sessionCreated);
      assertNotNull(sessionModified);
      assertNotNull(date("mobileSessionBinding", "createDate", sessionBindingId(sessionId)));
      assertNotNull(date("mobileSessionBinding", "modifyDate", sessionBindingId(sessionId)));
      assertEquals(deviceCreated, date("mobileDevice", "createDate", device));
      assertTrue(date("mobileDevice", "modifyDate", device).isAfter(deviceModified), "heartbeat moves the device modifyDate");

      Thread.sleep(50);
      MobileSessionService.heartbeat(Map.of("foreground", false, "screenAvailable", false));
      assertEquals(sessionCreated, date("mobileSession", "createDate", sessionId));
      assertTrue(date("mobileSession", "modifyDate", sessionId).isAfter(sessionModified), "heartbeat moves the session modifyDate");

      Thread.sleep(50);
      java.time.Instant beforeEdit = date("mobileDevice", "modifyDate", device);
      QSession bound = QContext.getQSession();
      QContext.init(instance, admin);
      var edited = new UpdateAction().execute(new UpdateInput().withTableName(MobileScannersQBitProducer.DEVICE)
         .withRecord(new QRecord().withValue("id", device).withValue("displayName", "Dock scanner").withValue("createDate", java.time.Instant.parse("2001-01-01T00:00:00Z"))));
      assertTrue(edited.getRecords().getFirst().getErrors() == null || edited.getRecords().getFirst().getErrors().isEmpty());
      QContext.init(instance, bound);
      assertEquals(deviceCreated, date("mobileDevice", "createDate", device), "an edit cannot change createDate");
      assertTrue(date("mobileDevice", "modifyDate", device).isAfter(beforeEdit), "an edit moves modifyDate");

      QRecord scan = MobileService.capture(scan());
      String scanId = scan.getValueString("id");
      assertNotNull(date("mobileScan", "createDate", scanId));
      assertNotNull(date("mobileScan", "modifyDate", scanId));
      assertTrue(java.time.Duration.between(date("mobileScan", "createDate", scanId), date("mobileScan", "modifyDate", scanId)).abs().getSeconds() < 1);
   }



   /***************************************************************************
    ** Upgrading a database made before the dates existed fills old rows from the table's own times.
    ***************************************************************************/
   @Test
   void schemaBackfillsRowsWrittenBeforeTheDatesExisted() throws Exception
   {
      org.junit.jupiter.api.Assumptions.assumeFalse(pg, "the backfill is exercised on H2 here");
      String device = approvedDevice();
      try(Connection connection = DriverManager.getConnection(jdbcUrl, dbUser, dbPassword))
      {
         try(var ps = connection.prepareStatement("UPDATE mobileDevice SET createDate = NULL, modifyDate = NULL WHERE id = ?"))
         {
            ps.setString(1, device);
            ps.executeUpdate();
         }
         String schema = new String(getClass().getResourceAsStream(schemaResource).readAllBytes(), StandardCharsets.UTF_8);
         for(String statement : schema.split(";"))
         {
            if(!statement.isBlank())
            {
               connection.createStatement().execute(statement);
            }
         }
      }
      QRecord stored = MobileService.get(MobileScannersQBitProducer.DEVICE, device);
      assertEquals(stored.getValueInstant("enrolledAt"), stored.getValueInstant("createDate"));
      assertNotNull(stored.getValueInstant("modifyDate"));
   }



   /***************************************************************************
    ** Read one date column straight from the database (credential tables cannot be read through QQQ).
    ***************************************************************************/
   private java.time.Instant date(String table, String column, String id) throws Exception
   {
      try(Connection connection = DriverManager.getConnection(jdbcUrl, dbUser, dbPassword);
         var statement = connection.prepareStatement(q(String.join("", List.of("SELECT ", column, " FROM ", table, " WHERE id = ?")))))
      {
         statement.setString(1, id);
         try(var results = statement.executeQuery())
         {
            assertTrue(results.next(), table + " row " + id);
            return (results.getTimestamp(1) == null ? null : results.getTimestamp(1).toInstant());
         }
      }
   }



   /***************************************************************************
    ** The private binding row that belongs to a session.
    ***************************************************************************/
   private String sessionBindingId(String sessionId) throws Exception
   {
      try(Connection connection = DriverManager.getConnection(jdbcUrl, dbUser, dbPassword);
         var statement = connection.prepareStatement(q("SELECT id FROM mobileSessionBinding WHERE sessionId = ?")))
      {
         statement.setString(1, sessionId);
         try(var results = statement.executeQuery())
         {
            assertTrue(results.next());
            return (results.getString(1));
         }
      }
   }



   /***************************************************************************
    ** Distinct event ID for each physical scan.
    ***************************************************************************/
   private Map<String, Serializable> scan()
   {
      return new HashMap<>(Map.of("eventId", UUID.randomUUID().toString(), "barcode", "00001234", "symbology", "CODE128", "scanSource", "datawedge", "capturedAt", "2026-10-29T12:00:00Z"));
   }



   /***************************************************************************
    ** Mock authentication that records every core session the logout executor ends.
    ***************************************************************************/
   public static class RecordingAuthenticationModule extends MockAuthenticationModule
   {
      static final List<String> LOGGED_OUT = Collections.synchronizedList(new ArrayList<>());



      /***************************************************************************
       ** Provider logout removes the stored core session, as the OAuth2 module does.
       ***************************************************************************/
      @Override
      public void logout(QInstance qInstance, String sessionUUID)
      {
         LOGGED_OUT.add(sessionUUID);
         QSessionStoreHelper.removeSession(sessionUUID);
      }
   }



   /***************************************************************************
    ** In-memory core session store that records removals in order.
    ***************************************************************************/
   private static final class RecordingSessionStore implements QSessionStoreProviderInterface
   {
      private final Map<String, QSession> sessions = new ConcurrentHashMap<>();
      private final List<String> removed = Collections.synchronizedList(new ArrayList<>());



      /***************************************************************************
       **
       ***************************************************************************/
      @Override
      public void store(String sessionUuid, QSession session, Duration ttl)
      {
         sessions.put(sessionUuid, session);
      }



      /***************************************************************************
       **
       ***************************************************************************/
      @Override
      public Optional<QSession> load(String sessionUuid)
      {
         return Optional.ofNullable(sessions.get(sessionUuid));
      }



      /***************************************************************************
       **
       ***************************************************************************/
      @Override
      public void remove(String sessionUuid)
      {
         removed.add(sessionUuid);
         sessions.remove(sessionUuid);
      }



      /***************************************************************************
       **
       ***************************************************************************/
      @Override
      public void touch(String sessionUuid)
      {
      }



      /***************************************************************************
       **
       ***************************************************************************/
      @Override
      public Duration getDefaultTtl()
      {
         return Duration.ofHours(1);
      }
   }



   /***************************************************************************
    ** What the core logout handler found when it started handling one request.
    ***************************************************************************/
   private record CoreLogoutObservation(boolean coreSessionPresent, int removalsBefore, int logoutsBefore)
   {
   }



   /***************************************************************************
    ** Install the recording authentication module and core session store.
    ***************************************************************************/
   private void recordCoreLogouts(RecordingSessionStore store)
   {
      instance.registerAuthenticationProvider(AuthScope.instanceDefault(), new QAuthenticationMetaData().withName("recording")
         .withType(QAuthenticationType.CUSTOM).withModuleCodeReference(new QCodeReference(RecordingAuthenticationModule.class)));
      QSessionStoreRegistry.getInstance().register(store);
   }



   /***************************************************************************
    ** The real route chain: scanner pre-handler, an observer, then core LogoutSpecV1.
    ***************************************************************************/
   private Javalin logoutServer(RecordingSessionStore store, List<CoreLogoutObservation> observations)
   {
      recordCoreLogouts(store);
      MobileScannersRouteProvider provider = new MobileScannersRouteProvider(instance);
      return Javalin.create(config ->
      {
         config.jetty.host = "127.0.0.1";
         config.routes.apiBuilder(provider.getJavalinEndpointGroup());
         config.routes.apiBuilder(() ->
         {
            ApiBuilder.before("/qqq/v1/logout", context -> observations.add(new CoreLogoutObservation(
               store.load(context.cookie("sessionUUID")).isPresent(), store.removed.size(), RecordingAuthenticationModule.LOGGED_OUT.size())));
            LogoutSpecV1 logout = new LogoutSpecV1();
            logout.setQInstance(instance);
            logout.defineRoute(new MiddlewareVersionV1(), "v1");
         });
      }).start(0);
   }



   /***************************************************************************
    ** POST the core logout with the given session cookie.
    ***************************************************************************/
   private HttpResponse<String> postLogout(Javalin server, String uuid, String body) throws Exception
   {
      HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/qqq/v1/logout"))
         .timeout(Duration.ofSeconds(10)).header("Cookie", "sessionUUID=" + uuid).header("Content-Type", "application/json")
         .POST(HttpRequest.BodyPublishers.ofString(body)).build();
      return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
   }



   /***************************************************************************
    ** Start an active heartbeat session whose core session is in the store.
    ***************************************************************************/
   private String activeSession(RecordingSessionStore store) throws Exception
   {
      bind(approvedDevice());
      String sessionId = (String) MobileSessionService.heartbeat(Map.of("foreground", true, "screenAvailable", true)).get("sessionId");
      store.store(scanner.getUuid(), scanner, Duration.ofHours(1));
      assertEquals("ACTIVE", MobileService.get(MobileScannersQBitProducer.SESSION, sessionId).getValueString("status"));
      return sessionId;
   }



   /***************************************************************************
    ** Provider sign-out: the pre-handler tombstones the row but leaves the core
    ** session to the core handler, which prepares native logout data before
    ** ending it. Previously the pre-handler ended the core session first.
    ***************************************************************************/
   @Test
   void coreLogoutWithNativeLogoutKeepsCoreSessionUntilCoreHandlerRuns() throws Exception
   {
      RecordingSessionStore store = new RecordingSessionStore();
      List<CoreLogoutObservation> observations = Collections.synchronizedList(new ArrayList<>());
      Javalin server = logoutServer(store, observations);
      try
      {
         String sessionId = activeSession(store);
         var response = postLogout(server, scanner.getUuid(), "{\"nativeLogout\":{\"postLogoutRedirectUri\":\"qqq-mobile://logout\"}}");
         assertEquals(200, response.statusCode());
         assertEquals(1, observations.size());
         assertTrue(observations.getFirst().coreSessionPresent(), "the pre-handler must not remove the core session");
         assertEquals(0, observations.getFirst().removalsBefore());
         assertEquals(0, observations.getFirst().logoutsBefore());
         assertEquals(List.of(scanner.getUuid()), RecordingAuthenticationModule.LOGGED_OUT);
         assertEquals(List.of(scanner.getUuid()), store.removed);
         assertTrue(store.load(scanner.getUuid()).isEmpty());
         QRecord session = MobileService.get(MobileScannersQBitProducer.SESSION, sessionId);
         assertEquals("ENDED", session.getValueString("status"));
         assertEquals("SIGN_OUT", session.getValueString("endReason"));
         assertEquals("DELEGATED", session.getValueString("authCleanupStatus"));
         assertNotNull(session.getValueInstant("authCleanupAt"));
         assertNotNull(session.getValueInstant("endedAt"));
         assertFalse(session.getValueBoolean("screenAvailable"));
         assertFalse(session.getValueBoolean("foreground"));
         assertThrows(QException.class, MobileSessionService::requireNotEnded);
      }
      finally
      {
         server.stop();
      }
   }



   /***************************************************************************
    ** Ending the current session directly still runs the core logout itself.
    ***************************************************************************/
   @Test
   void endCurrentStillPerformsCoreLogout() throws Exception
   {
      RecordingSessionStore store = new RecordingSessionStore();
      recordCoreLogouts(store);
      String sessionId = activeSession(store);
      Map<String, Object> ended = MobileSessionService.endCurrent(Map.of("reason", "SIGN_OUT"));
      assertEquals(sessionId, ended.get("sessionId"));
      assertEquals("ENDED", ended.get("status"));
      assertEquals(List.of(scanner.getUuid()), RecordingAuthenticationModule.LOGGED_OUT);
      // The provider logout and the service's own removal both clear the store; neither is skipped.
      assertEquals(List.of(scanner.getUuid(), scanner.getUuid()), store.removed);
      assertTrue(store.load(scanner.getUuid()).isEmpty());
      QRecord session = MobileService.get(MobileScannersQBitProducer.SESSION, sessionId);
      assertEquals("SIGN_OUT", session.getValueString("endReason"));
      assertEquals("REQUESTED", session.getValueString("authCleanupStatus"));
      assertNotNull(session.getValueInstant("authCleanupAt"));
      assertThrows(QException.class, MobileSessionService::requireNotEnded);
   }



   /***************************************************************************
    ** Ordinary logout ends the mobile row and the core session exactly once, and
    ** an unbound cookie still reaches the core handler.
    ***************************************************************************/
   @Test
   void plainCoreLogoutEndsMobileRowAndCoreSessionOnce() throws Exception
   {
      RecordingSessionStore store = new RecordingSessionStore();
      List<CoreLogoutObservation> observations = Collections.synchronizedList(new ArrayList<>());
      Javalin server = logoutServer(store, observations);
      try
      {
         String sessionId = activeSession(store);
         var response = postLogout(server, scanner.getUuid(), "");
         assertEquals(200, response.statusCode());
         assertTrue(observations.getFirst().coreSessionPresent());
         assertEquals(List.of(scanner.getUuid()), RecordingAuthenticationModule.LOGGED_OUT);
         assertEquals(List.of(scanner.getUuid()), store.removed);
         QRecord session = MobileService.get(MobileScannersQBitProducer.SESSION, sessionId);
         assertEquals("ENDED", session.getValueString("status"));
         assertEquals("SIGN_OUT", session.getValueString("endReason"));
         assertEquals("DELEGATED", session.getValueString("authCleanupStatus"));
         assertThrows(QException.class, MobileSessionService::requireNotEnded);

         String unbound = UUID.randomUUID().toString();
         assertEquals(200, postLogout(server, unbound, "").statusCode());
         assertEquals(List.of(scanner.getUuid(), unbound), RecordingAuthenticationModule.LOGGED_OUT);
         assertEquals("DELEGATED", MobileService.get(MobileScannersQBitProducer.SESSION, sessionId).getValueString("authCleanupStatus"));
      }
      finally
      {
         server.stop();
      }
   }
}
