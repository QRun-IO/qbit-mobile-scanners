/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

package com.kingsrook.examples.echo.demo;


import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import com.kingsrook.examples.echo.EchoSourceReadPermissions;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.model.metadata.code.QCodeReference;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import com.kingsrook.qqq.backend.core.model.metadata.joins.JoinOn;
import com.kingsrook.qqq.backend.core.model.metadata.joins.JoinType;
import com.kingsrook.qqq.backend.core.model.metadata.joins.QJoinMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.layout.QAppMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.layout.QAppSection;
import com.kingsrook.qqq.backend.core.model.metadata.permissions.PermissionLevel;
import com.kingsrook.qqq.backend.core.model.metadata.permissions.QPermissionRules;
import com.kingsrook.qqq.backend.core.model.metadata.tables.Association;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QFieldSection;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.tables.Tier;
import com.kingsrook.qqq.backend.module.rdbms.model.metadata.RDBMSTableBackendDetails;


/*******************************************************************************
 ** Synthetic, read-only browsing fixtures for the local demo. Ordinary metadata
 ** owns sections and relationships; no custom mobile endpoints are involved.
 *******************************************************************************/
final class MobileTestData
{
   static final String ORDERS = "testOrder";
   static final String ITEMS = "testOrderItem";
   static final String EVENTS = "testOrderEvent";
   static final List<String> TABLES = List.of(ORDERS, ITEMS, EVENTS);
   static final int ORDER_COUNT = 1000;



   /***************************************************************************
    ** Keep all fixtures in the demo, visible to the ordinary Echo demo reader.
    ***************************************************************************/
   static void register(QInstance instance)
   {
      QTableMetaData orders = table(ORDERS, "Test Orders");
      section(orders, "overview", "Order overview", "id:INTEGER", "reference:STRING", "status:STRING", "priority:STRING", "orderDate:DATE", "requestedDate:DATE", "expedited:BOOLEAN");
      section(orders, "customer", "Customer", "customerCode:STRING", "customerName:STRING", "contactName:STRING", "email:STRING", "phone:STRING", "purchaseOrder:STRING");
      section(orders, "shipping", "Shipping", "addressLine1:STRING", "addressLine2:STRING", "city:STRING", "region:STRING", "postalCode:STRING", "country:STRING", "carrier:STRING", "trackingNumber:STRING");
      section(orders, "amounts", "Amounts", "currency:STRING", "subtotal:DECIMAL", "tax:DECIMAL", "shippingCost:DECIMAL", "total:DECIMAL", "paid:BOOLEAN");
      section(orders, "warehouse", "Warehouse", "warehouse:STRING", "bin:STRING", "itemCount:INTEGER", "weightKg:DECIMAL", "fragile:BOOLEAN", "lotCode:STRING");
      section(orders, "notes", "Notes and audit", "instructions:STRING", "notes:STRING", "createdAt:DATE_TIME", "updatedAt:DATE_TIME", "externalReference:STRING", "optionalNote:STRING");
      orders.withRecordLabelFormatAndFields("%s — %s", "reference", "customerName");
      orders.withSearchFields(List.of("reference", "customerName"));
      for(String name : List.of("subtotal", "tax", "shippingCost", "total"))
      {
         orders.getField(name).withDisplayFormat("$%,.2f");
      }
      orders.getField("weightKg").withDisplayFormat("%,.2f kg");

      QTableMetaData items = table(ITEMS, "Order Items");
      section(items, "item", "Item", "id:INTEGER", "reference:STRING", "sku:STRING", "quantity:INTEGER", "description:STRING", "orderId:INTEGER");
      section(items, "pricing", "Pricing and handling", "unitPrice:DECIMAL", "lineTotal:DECIMAL", "bin:STRING", "lotCode:STRING", "fragile:BOOLEAN", "notes:STRING");
      items.withRecordLabelFormatAndFields("%s · %s × %s", "reference", "quantity", "sku");
      items.withSearchFields(List.of("reference", "sku", "description"));
      items.getField("unitPrice").withDisplayFormat("$%,.2f");
      items.getField("lineTotal").withDisplayFormat("$%,.2f");

      QTableMetaData events = table(EVENTS, "Order History");
      section(events, "event", "History entry", "id:INTEGER", "status:STRING", "createdAt:DATE_TIME", "notes:STRING", "reference:STRING", "orderId:INTEGER");
      events.withRecordLabelFormatAndFields("%s · %s", "reference", "status");
      events.withSearchFields(List.of("reference", "status", "notes"));
      instance.addTable(orders);
      instance.addTable(items);
      instance.addTable(events);
      associate(instance, orders, items, "Items");
      associate(instance, orders, events, "History");
      instance.addApp(new QAppMetaData().withName("mobileTestData").withLabel("Test Data").withPermissionRules(readRules())
         .withSection(new QAppSection().withName("browse").withLabel("Synthetic test records").withTables(TABLES)));
   }



   /***************************************************************************
    ** Native read permission enforcement also protects related-record queries.
    ***************************************************************************/
   private static QPermissionRules readRules()
   {
      return new QPermissionRules().withLevel(PermissionLevel.HAS_ACCESS_PERMISSION)
         .withCustomPermissionChecker(new QCodeReference(EchoSourceReadPermissions.class));
   }



   /***************************************************************************
    ** Physical names deliberately match metadata names for the demo's H2 schema.
    ***************************************************************************/
   private static QTableMetaData table(String name, String label)
   {
      return new QTableMetaData().withName(name).withLabel(label).withBackendName(EchoDemo.BACKEND)
         .withBackendDetails(new RDBMSTableBackendDetails().withTableName(name)).withPrimaryKeyField("id").withPermissionRules(readRules());
   }



   /***************************************************************************
    ** The ordinary metadata section controls order and grouping on every client.
    ***************************************************************************/
   private static void section(QTableMetaData table, String name, String label, String... definitions)
   {
      List<String> names = new ArrayList<>();
      for(String definition : definitions)
      {
         String[] parts = definition.split(":");
         names.add(parts[0]);
         table.withField(new QFieldMetaData(parts[0], QFieldType.valueOf(parts[1])).withIsEditable(false));
      }
      table.withSection(new QFieldSection().withName(name).withLabel(label).withTier(Tier.T1).withFieldNames(names));
   }



   /***************************************************************************
    ** Associations use declared joins, never client-inferred foreign-key names.
    ***************************************************************************/
   private static void associate(QInstance instance, QTableMetaData parent, QTableMetaData child, String label)
   {
      String join = parent.getName() + "_" + child.getName();
      instance.addJoin(new QJoinMetaData().withName(join).withLeftTable(parent.getName()).withRightTable(child.getName())
         .withType(JoinType.ONE_TO_MANY).withJoinOn(new JoinOn("id", "orderId")));
      parent.withAssociation(new Association().withName(label).withAssociatedTableName(child.getName()).withJoinName(join));
   }



   /***************************************************************************
    ** Add only missing fixture rows. Reapplying never resets photos or edits.
    ** This metadata-derived schema is intentionally H2-only and demo-only.
    ***************************************************************************/
   static void initialize(Connection connection, QInstance instance) throws SQLException
   {
      for(String name : TABLES)
      {
         QTableMetaData table = instance.getTable(name);
         List<QFieldMetaData> fields = new ArrayList<>(table.getFields().values());
         List<String> columns = new ArrayList<>();
         for(QFieldMetaData field : fields)
         {
            String type = switch(field.getType())
            {
               case INTEGER -> "INTEGER";
               case BOOLEAN -> "BOOLEAN";
               case DATE -> "DATE";
               case DATE_TIME -> "TIMESTAMP";
               case DECIMAL -> "DECIMAL(16,2)";
               default -> "VARCHAR(4000)";
            };
            columns.add(field.getName() + " " + type + (field.getName().equals("id") ? " PRIMARY KEY" : ""));
         }
         try(Statement statement = connection.createStatement())
         {
            statement.execute(String.join("", List.of("CREATE TABLE IF NOT EXISTS ", name, " (", String.join(",", columns), ")")));
            if(!name.equals(ORDERS))
            {
               statement.execute(String.join("", List.of("CREATE INDEX IF NOT EXISTS idx_", name, "_order ON ", name, " (orderId)")));
            }
         }
         String names = String.join(",", fields.stream().map(QFieldMetaData::getName).toList());
         String placeholders = String.join(",", java.util.Collections.nCopies(fields.size(), "?"));
         String sql = String.join("", List.of("INSERT INTO ", name, " (", names, ") SELECT ", placeholders, " WHERE NOT EXISTS (SELECT 1 FROM ", name, " WHERE id = ?)"));
         int perOrder = name.equals(ORDERS) ? 1 : name.equals(ITEMS) ? 12 : 3;
         boolean autoCommit = connection.getAutoCommit();
         connection.setAutoCommit(false);
         try(PreparedStatement insert = connection.prepareStatement(sql))
         {
            for(int id = 1; id <= ORDER_COUNT * perOrder; id++)
            {
               int order = (id - 1) / perOrder + 1;
               for(int index = 0; index < fields.size(); index++)
               {
                  insert.setObject(index + 1, value(name, fields.get(index), id, order));
               }
               insert.setInt(fields.size() + 1, id);
               insert.addBatch();
               if(id % 250 == 0)
               {
                  insert.executeBatch();
               }
            }
            insert.executeBatch();
            connection.commit();
         }
         catch(SQLException failure)
         {
            connection.rollback();
            throw failure;
         }
         finally
         {
            connection.setAutoCommit(autoCommit);
         }
      }
   }



   /***************************************************************************
    ** Deterministic, obviously synthetic values exercise long, empty, Unicode,
    ** leading-zero, numeric, boolean, date and date-time display paths.
    ***************************************************************************/
   private static Object value(String table, QFieldMetaData field, int id, int order)
   {
      return switch(field.getName())
      {
         case "id" -> id;
         case "orderId" -> order;
         case "reference" -> (table.equals(ORDERS) ? "TEST-" : table.equals(ITEMS) ? "ITEM-" : "EVENT-") + String.format(java.util.Locale.ROOT, "%06d", id);
         case "customerName" -> "Synthetic Customer " + order + (order % 3 == 0 ? " — Café & Supply" : "");
         case "customerCode", "sku", "lotCode", "externalReference", "postalCode" -> String.format(java.util.Locale.ROOT, "%08d", id);
         case "email" -> "customer" + order + "@example.invalid";
         case "phone" -> "Not a real telephone number";
         case "status" -> List.of("New", "Picking", "Packed", "Shipped", "On hold").get(id % 5);
         case "priority" -> id % 4 == 0 ? "High" : "Normal";
         case "currency" -> "USD";
         case "country" -> "US";
         case "description" -> "Synthetic product " + id + " — reusable storage container with a deliberately long description for wrapping";
         case "notes", "instructions" -> "Synthetic test data only.\nOrder " + order + ": inspect all sides and attach a photo.\nAccents: café, naïve; symbols: & / +.";
         case "optionalNote", "addressLine2" -> id % 2 == 0 ? null : "Optional example " + id;
         case "itemCount" -> 12;
         default -> switch(field.getType())
         {
            case BOOLEAN -> id % 2 == 0;
            case INTEGER -> id % 9 + 1;
            case DECIMAL -> BigDecimal.valueOf(1000L + id, 2);
            case DATE -> LocalDate.of(2026, 1, 1).plusDays(id % 300);
            case DATE_TIME -> LocalDateTime.of(2026, 1, 1, 10, 30).plusHours(id);
            default -> "Test " + field.getName() + " " + order;
         };
      };
   }
}
