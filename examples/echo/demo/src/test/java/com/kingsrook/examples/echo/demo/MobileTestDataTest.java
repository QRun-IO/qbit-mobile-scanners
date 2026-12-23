/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

package com.kingsrook.examples.echo.demo;


import java.sql.DriverManager;
import java.util.UUID;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;


/*******************************************************************************
 ** Fixture volume, relationships, variety and preserving reapplication on H2.
 *******************************************************************************/
class MobileTestDataTest
{
   /***************************************************************************
    ** Every section uses real fields and every child belongs to one test order.
    ** Existing fixture values survive repeated startup, just like attachments.
    ***************************************************************************/
   @Test
   void seedsRichRelatedRecordsWithoutReplacingExistingRows() throws Exception
   {
      QInstance instance = new QInstance();
      MobileTestData.register(instance);
      var table = instance.getTable(MobileTestData.ORDERS);
      assertEquals(39, table.getFields().size());
      assertEquals(6, table.getSections().size());
      assertEquals(2, table.getAssociations().size());
      assertTrue(table.getSections().stream().flatMap(section -> section.getFieldNames().stream()).allMatch(table.getFields()::containsKey));
      try(var connection = DriverManager.getConnection("jdbc:h2:mem:" + UUID.randomUUID() + ";DATABASE_TO_UPPER=FALSE"); var statement = connection.createStatement())
      {
         MobileTestData.initialize(connection, instance);
         statement.executeUpdate("UPDATE testOrder SET notes = 'Retain this value' WHERE id = 1");
         MobileTestData.initialize(connection, instance);
         for(String name : MobileTestData.TABLES)
         {
            try(var rows = statement.executeQuery(String.join("", java.util.List.of("SELECT COUNT(*) FROM ", name))))
            {
               rows.next();
               assertEquals(name.equals(MobileTestData.ORDERS) ? 1000 : name.equals(MobileTestData.ITEMS) ? 12000 : 3000, rows.getInt(1));
            }
         }
         try(var rows = statement.executeQuery("SELECT notes, customerCode, optionalNote FROM testOrder WHERE id = 1"))
         {
            rows.next();
            assertEquals("Retain this value", rows.getString(1));
            assertEquals("00000001", rows.getString(2));
            assertEquals("Optional example 1", rows.getString(3));
         }
         try(var rows = statement.executeQuery("SELECT COUNT(*) FROM testOrderItem i JOIN testOrder o ON i.orderId = o.id WHERE o.id = 26"))
         {
            rows.next();
            assertEquals(12, rows.getInt(1));
         }
      }
   }
}
