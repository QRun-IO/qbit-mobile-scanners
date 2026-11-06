/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

package com.kingsrook.examples.echo;


import java.nio.charset.StandardCharsets;
import java.util.UUID;
import com.kingsrook.qbits.documentgeneration.GenerationPorts;
import com.kingsrook.qbits.mobilescanners.EchoMobileFixture;
import com.kingsrook.qbits.mobilescanners.MobileDeviceAuthorization;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;


/*******************************************************************************
 ** Isolated PostgreSQL 17 contract: numeric bindings, preserving DDL and pin CAS.
 *******************************************************************************/
class EchoPostgresTest
{
   /***************************************************************************
    ** No production database credentials are used; the caller supplies a fixture.
    ***************************************************************************/
   @Test
   @EnabledIfSystemProperty(named = "echo.postgres.url", matches = ".+")
   void setupAndPinUseNativeIntegerBindings() throws Exception
   {
      PGSimpleDataSource dataSource = new PGSimpleDataSource();
      dataSource.setURL(System.getProperty("echo.postgres.url"));
      dataSource.setUser("postgres");
      String schema = "echo_fixture_" + UUID.randomUUID().toString().replace("-", "");
      try(var connection = dataSource.getConnection(); var statement = connection.createStatement())
      {
         assertEquals(17, connection.getMetaData().getDatabaseMajorVersion());
         statement.execute("CREATE SCHEMA " + schema);
      }
      dataSource.setCurrentSchema(schema);
      try
      {
         String sql;
         try(var resource = getClass().getResourceAsStream("/db/echo-postgres.sql"))
         {
            sql = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
         }
         try(var connection = dataSource.getConnection(); var statement = connection.createStatement())
         {
            statement.execute(sql);
         }
         new EchoMobileFixture(new QInstance(), "jdbc:h2:mem:" + schema + ";DATABASE_TO_UPPER=FALSE;DB_CLOSE_DELAY=-1");
         var identity = MobileDeviceAuthorization.captureCurrent().orElseThrow();
         EchoStore store = new EchoStore(dataSource);
         store.begin("synthetic-run", identity);
         var destination = new EchoDestinations.Destination("synthetic-printer", "4x6", "synthetic-revision", 101600, 152400, 300, 300);
         store.select("synthetic-run", identity, destination, new EchoDestinations.Document(7, 11), 3);
         assertEquals(3, store.copies("synthetic-run", identity));
         try(var connection = dataSource.getConnection(); var statement = connection.createStatement())
         {
            statement.execute("INSERT INTO echo_scan(id,runId,eventId,actorId,deviceId,mobileScanId,barcode,symbology,rendererSymbology,scanSource,capturedAt,receivedAt,state)"
               + " VALUES ('synthetic-scan','synthetic-run','synthetic-event','synthetic-actor','synthetic-device','synthetic-mobile-scan','001234','CODE128','code128','fixture','fixture','fixture','IN_FLIGHT')");
         }
         var plan = new EchoDestinations.Plan(7, 11, new GenerationPorts.Stock(101600, 152400, 3000, 3000, 3000, 3000, 300), GenerationPorts.Format.ZPL);
         store.requireUnadmitted("synthetic-run", identity, "new-scan", 3);
         assertThrows(QException.class, () -> store.requireUnadmitted("synthetic-run", identity, "synthetic-scan", 3));
         store.pin("synthetic-scan", plan);
         assertThrows(EchoStore.PinNotWon.class, () -> store.pin("synthetic-scan", plan));
         assertThrows(QException.class, () -> store.reject("synthetic-run", "synthetic-scan", "synthetic-event"));
         try(var connection = dataSource.getConnection(); var statement = connection.createStatement())
         {
            statement.execute("INSERT INTO echo_scan(id,runId,eventId,actorId,deviceId,mobileScanId,barcode,symbology,rendererSymbology,scanSource,capturedAt,receivedAt,state)"
               + " VALUES ('rejected-scan','synthetic-run','rejected-event','synthetic-actor','synthetic-device','rejected-mobile','synthetic','QRCODE','qr','fixture','fixture','fixture','IN_FLIGHT')");
            statement.execute("UPDATE echo_run SET pendingEventId='rejected-event' WHERE id='synthetic-run'");
         }
         assertThrows(QException.class, () -> store.requireUnadmitted("synthetic-run", identity, "new-scan", 3));
         store.reject("synthetic-run", "rejected-scan", "rejected-event");
         assertThrows(EchoStore.PinNotWon.class, () -> store.pin("rejected-scan", plan));
         store.requireUnadmitted("synthetic-run", identity, "new-scan", 3);

         try(var connection = dataSource.getConnection(); var statement = connection.createStatement())
         {
            statement.execute(sql);
            try(var rows = statement.executeQuery("SELECT templateId,templateRevisionId,topMicrons,barcode,rendererValue,humanReadable FROM echo_scan WHERE id='synthetic-scan'"))
            {
               assertTrue(rows.next());
               assertEquals(7, rows.getInt(1));
               assertEquals(11, rows.getInt(2));
               assertEquals(3000, rows.getInt(3));
               assertEquals("001234", rows.getString(4));
               assertEquals(null, rows.getString(5));
               assertEquals(null, rows.getString(6));
            }
         }
      }
      finally
      {
         EchoMobileFixture.clear();
         try(var connection = dataSource.getConnection(); var statement = connection.createStatement())
         {
            statement.execute("DROP SCHEMA " + schema + " CASCADE");
         }
      }
   }
}
