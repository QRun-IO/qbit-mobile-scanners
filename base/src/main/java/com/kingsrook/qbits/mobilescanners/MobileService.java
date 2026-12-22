/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

package com.kingsrook.qbits.mobilescanners;


import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import com.kingsrook.qqq.backend.core.actions.QBackendTransaction;
import com.kingsrook.qqq.backend.core.actions.tables.GetAction;
import com.kingsrook.qqq.backend.core.actions.tables.InsertAction;
import com.kingsrook.qqq.backend.core.actions.tables.QueryAction;
import com.kingsrook.qqq.backend.core.actions.tables.UpdateAction;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QBadRequestException;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.exceptions.QPermissionDeniedException;
import com.kingsrook.qqq.backend.core.model.actions.tables.get.GetInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.insert.InsertInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QFilterCriteria;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QueryInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.update.UpdateInput;
import com.kingsrook.qqq.backend.core.model.data.QRecord;


/*******************************************************************************
 ** Persistence and authorization shared by routes and native process steps.
 *******************************************************************************/
public final class MobileService
{
   static final ThreadLocal<QBackendTransaction> TRANSACTION = new ThreadLocal<>();

   static final List<String> DEVICE_INFO_FIELDS = List.of("manufacturer", "model", "osVersion", "appVersion");
   static final int AIM_IDENTIFIER_LENGTH = 3;
   static final int RAW_DATA_MAXIMUM_BYTES = 8192;
   static final int RAW_DATA_MAXIMUM_CHARACTERS = 10924;
   private static final Pattern AIM_IDENTIFIER = Pattern.compile("^\\][A-Za-z][0-9A-Za-z]$");



   /***************************************************************************
    ** No service instances or global mutable storage.
    ***************************************************************************/
   private MobileService()
   {
   }



   /***************************************************************************
    ** Register once; a guessed installation ID never rotates an approved token.
    ***************************************************************************/
   public static Map<String, Object> enroll(Map<String, Object> input) throws QException
   {
      MobilePermissions.require(MobilePermissions.SCAN);
      MobileSessionService.requireNotEnded();
      String id = uuid(required(input, "installationId", 36));
      if(get(MobileScannersQBitProducer.DEVICE, id) != null || get(MobileScannersQBitProducer.CREDENTIAL, id) != null)
      {
         throw new EnrollmentConflictException();
      }
      byte[] entropy = new byte[32];
      new SecureRandom().nextBytes(entropy);
      String token = Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
      QRecord credential = new QRecord().withValue("id", id).withValue("tokenHash", hash(token));
      QRecord device = new QRecord().withValue("id", id).withValue("installationId", id).withValue("status", "PENDING")
         .withValue("enrolledBy", userId()).withValue("enrolledAt", Instant.now());
      device.setValue("displayName", optional(input, "displayName", 200));
      for(String name : DEVICE_INFO_FIELDS)
      {
         device.setValue(name, optional(input, name, 200));
      }
      String shortName = optional(input, "shortName", 32);
      device.setValue("shortName", shortName == null ? "scanner-" + id.replace("-", "").substring(0, 12) : MobileDeviceProfileCustomizer.canonical(shortName));
      device.setValue("description", optional(input, "description", 2000));
      for(int attempt = 0; ; attempt++)
      {
         try
         {
            transaction(() ->
            {
               insert(MobileScannersQBitProducer.CREDENTIAL, credential);
               insert(MobileScannersQBitProducer.DEVICE, device);
               return null;
            });
            break;
         }
         catch(QException failure)
         {
            if(shortName != null || attempt >= 3 || !shortNameExists(device.getValueString("shortName")))
            {
               throw failure;
            }
            credential.getErrors().clear();
            device.getErrors().clear();
            device.setValue("shortName", "scanner-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24));
         }
      }
      return Map.of("deviceId", id, "deviceToken", token, "status", "PENDING", "shortName", device.getValueString("shortName"),
         "displayName", Objects.toString(device.getValueString("displayName"), ""), "description", Objects.toString(device.getValueString("description"), ""));
   }



   /***************************************************************************
    ** Retry only generated-name collisions after the failed transaction rolls back.
    ***************************************************************************/
   private static boolean shortNameExists(String name) throws QException
   {
      return internally(() -> !new QueryAction().execute(new QueryInput().withTableName(MobileScannersQBitProducer.DEVICE)
         .withFilter(new QQueryFilter(new QFilterCriteria("shortName", QCriteriaOperator.EQUALS, name)).withLimit(1)))
         .getRecords().isEmpty());
   }



   /***************************************************************************
    ** Compare a token digest in constant time; return no credential material.
    ***************************************************************************/
   static QRecord authenticateDevice(String id, String token) throws QException
   {
      if(id == null || token == null || token.length() > 128)
      {
         throw new QPermissionDeniedException("Invalid device credential.");
      }
      QRecord credential = get(MobileScannersQBitProducer.CREDENTIAL, id);
      String stored = credential == null ? "" : credential.getValueString("tokenHash");
      if(!MessageDigest.isEqual(stored.getBytes(StandardCharsets.UTF_8), hash(token).getBytes(StandardCharsets.UTF_8)))
      {
         throw new QPermissionDeniedException("Invalid device credential.");
      }
      QRecord device = get(MobileScannersQBitProducer.DEVICE, id);
      if(device == null)
      {
         throw new QPermissionDeniedException("Invalid device credential.");
      }
      return device;
   }



   /***************************************************************************
    ** Re-read status for every operation, including resumed asynchronous steps.
    ***************************************************************************/
   static QRecord requireApproved(String id) throws QException
   {
      QRecord device = id == null ? null : get(MobileScannersQBitProducer.DEVICE, id);
      if(device == null || !"APPROVED".equals(device.getValueString("status")))
      {
         throw new QPermissionDeniedException("This device is not approved.");
      }
      return device;
   }



   /***************************************************************************
    ** Only admin processes may change device approval.
    ***************************************************************************/
   public static void setApproval(String deviceId, boolean approved) throws QException
   {
      MobileSessionService.withActiveSession(() ->
      {
         applyApproval(deviceId, approved);
         return null;
      });
   }



   /***************************************************************************
    ** Approval writes execute inside the active-session authorization boundary.
    ***************************************************************************/
   private static void applyApproval(String deviceId, boolean approved) throws QException
   {
      MobilePermissions.require(MobilePermissions.ADMIN);
      if(get(MobileScannersQBitProducer.DEVICE, deviceId) == null)
      {
         throw new QException("Device not found.");
      }
      QRecord record = new QRecord().withValue("id", deviceId).withValue("status", approved ? "APPROVED" : "REVOKED")
         .withValue("approvedBy", userId()).withValue("approvedAt", Instant.now());
      internally(() ->
      {
         var output = new UpdateAction().execute(new UpdateInput().withTableName(MobileScannersQBitProducer.DEVICE).withTransaction(TRANSACTION.get()).withRecord(record));
         check(output.getRecords().getFirst());
         return null;
      });
   }



   /***************************************************************************
    ** A failed bulk approval rolls back the entire confirmed selection.
    ***************************************************************************/
   static void setApproval(List<String> ids, boolean approved) throws QException
   {
      MobileSessionService.withActiveSession(() -> transaction(() ->
      {
         for(String id : ids)
         {
            applyApproval(id, approved);
         }
         return null;
      }));
   }



   /***************************************************************************
    ** Related writes require a real backend transaction, never the no-op base.
    ***************************************************************************/
   static <T> T transaction(Operation<T> operation) throws QException
   {
      if(TRANSACTION.get() != null)
      {
         return operation.run();
      }
      try(QBackendTransaction transaction = QBackendTransaction.openFor(new GetInput().withTableName(MobileScannersQBitProducer.DEVICE)))
      {
         if(transaction.getClass().equals(QBackendTransaction.class))
         {
            throw new QException("Mobile scanners requires a transactional storage backend.");
         }
         TRANSACTION.set(transaction);
         try
         {
            T result = operation.run();
            transaction.commit();
            return result;
         }
         catch(Exception failure)
         {
            transaction.rollback();
            throw failure;
         }
         finally
         {
            TRANSACTION.remove();
         }
      }
   }



   /***************************************************************************
    ** A deterministic primary key deduplicates request retries across servers.
    ***************************************************************************/
   static QRecord capture(Map<String, Serializable> input) throws QException
   {
      return capture(input, MobileScannersQBitProducer.CAPTURE);
   }



   /***************************************************************************
    ** Process identity comes from the executing backend step, never its values.
    ***************************************************************************/
   static QRecord capture(Map<String, Serializable> input, String processName) throws QException
   {
      return capture(input, processName, MobileScannersQBitProducer.APP);
   }



   /***************************************************************************
    ** Host code supplies application metadata identity, never request values.
    ***************************************************************************/
   static QRecord capture(Map<String, Serializable> input, String processName, String appId) throws QException
   {
      return MobileSessionService.withActiveSession(() -> captureApproved(input, processName, appId));
   }



   /***************************************************************************
    ** Serialize the local authorization check and write with session ending.
    ***************************************************************************/
   private static QRecord captureApproved(Map<String, Serializable> input, String processName, String appId) throws QException
   {
      MobilePermissions.require(MobilePermissions.SCAN);
      String deviceId = QContext.getQSession() instanceof VerifiedDeviceSession verified ? verified.deviceId() : null;
      QRecord device = requireApproved(deviceId);
      String eventId = uuid(required(input, "eventId", 36));
      String barcode = required(input, "barcode", 4096);
      String capturedAt = required(input, "capturedAt", 40);
      Instant captured;
      try
      {
         captured = Instant.parse(capturedAt);
      }
      catch(Exception e)
      {
         throw new QException("capturedAt must be an ISO-8601 timestamp.");
      }
      String id = hash(deviceId + ":" + eventId);
      String scanSource = normalizedScanSource(optional(input, "scanSource", 200));
      String symbology = normalizedSymbology(optional(input, "symbology", 200), scanSource);
      String aimIdentifier = aimIdentifier(input);
      String rawDataBase64 = rawDataBase64(input);
      QRecord record = new QRecord().withValue("id", id).withValue("deviceId", deviceId).withValue("eventId", eventId)
         .withValue("barcode", barcode).withValue("symbology", symbology).withValue("scanSource", scanSource)
         .withValue("aimIdentifier", aimIdentifier).withValue("rawDataBase64", rawDataBase64)
         .withValue("capturedAt", captured).withValue("receivedAt", Instant.now()).withValue("userId", userId())
         .withValue("appId", appId).withValue("processName", processName);
      for(String field : new String[] { "manufacturer", "model", "osVersion", "appVersion" })
      {
         record.setValue(field, device.getValue(field));
      }
      QRecord existing = get(MobileScannersQBitProducer.SCAN, id);
      if(existing != null)
      {
         return sameEvent(existing, record);
      }
      try
      {
         return insert(MobileScannersQBitProducer.SCAN, record);
      }
      catch(QException failure)
      {
         // A concurrent retry may win the primary-key insert; verify its payload.
         existing = get(MobileScannersQBitProducer.SCAN, id);
         if(existing != null)
         {
            return sameEvent(existing, record);
         }
         throw failure;
      }
   }



   /***************************************************************************
    ** Reusing a request ID for another scan is an error, not a silent overwrite.
    ***************************************************************************/
   private static QRecord sameEvent(QRecord existing, QRecord requested) throws QException
   {
      String originalSource = normalizedScanSource(existing.getValueString("scanSource"));
      String originalSymbology = normalizedSymbology(existing.getValueString("symbology"), originalSource);
      if(!originalSource.equals(requested.getValueString("scanSource")) || !originalSymbology.equals(requested.getValueString("symbology")))
      {
         throw new QException("This eventId was already used for a different scan.");
      }
      for(String field : new String[] { "barcode", "userId", "processName", "appId", "aimIdentifier", "rawDataBase64" })
      {
         // Absent (NULL) and present metadata are different events, including historical rows.
         if(!Objects.equals(existing.getValueString(field), requested.getValueString(field)))
         {
            throw new QException("This eventId was already used for a different scan.");
         }
      }
      existing.setValue("scanSource", originalSource);
      existing.setValue("symbology", originalSymbology);
      return existing;
   }



   /***************************************************************************
    ** Optional original AIM identifier, for example ]C1; absent stays absent and
    ** is never guessed from the symbology.
    ***************************************************************************/
   static String aimIdentifier(Map<String, ?> input) throws QException
   {
      String value = optional(input, "aimIdentifier", AIM_IDENTIFIER_LENGTH);
      if(value != null && !AIM_IDENTIFIER.matcher(value).matches())
      {
         throw new QBadRequestException("aimIdentifier must be a three character AIM identifier such as ]C1.");
      }
      return value;
   }



   /***************************************************************************
    ** Optional exact SDK raw bytes as canonical padded Base64. Bytes are never
    ** decoded into text, trimmed or compared with the barcode string.
    ***************************************************************************/
   static String rawDataBase64(Map<String, ?> input) throws QException
   {
      String value = optional(input, "rawDataBase64", RAW_DATA_MAXIMUM_CHARACTERS);
      if(value == null)
      {
         return null;
      }
      byte[] decoded;
      try
      {
         decoded = Base64.getDecoder().decode(value);
      }
      catch(IllegalArgumentException e)
      {
         throw new QBadRequestException("rawDataBase64 must be canonical padded Base64.");
      }
      if(decoded.length < 1 || decoded.length > RAW_DATA_MAXIMUM_BYTES || !Base64.getEncoder().encodeToString(decoded).equals(value))
      {
         throw new QBadRequestException("rawDataBase64 must be canonical padded Base64 of 1 to " + RAW_DATA_MAXIMUM_BYTES + " bytes.");
      }
      return value;
   }



   /***************************************************************************
    ** Legacy clients may omit source; absence must not invent a capture method.
    ***************************************************************************/
   private static String normalizedScanSource(String scanSource)
   {
      return scanSource == null || scanSource.isBlank() ? "UNKNOWN" : scanSource;
   }



   /***************************************************************************
    ** Preserve decoder identifiers exactly; barcode text never implies a type.
    ***************************************************************************/
   private static String normalizedSymbology(String symbology, String scanSource)
   {
      return symbology == null || symbology.isBlank() ? ("manual".equalsIgnoreCase(scanSource) ? "MANUAL" : "UNKNOWN") : symbology;
   }



   /***************************************************************************
    ** Read only through QQQ and the narrowly scoped internal permission grant.
    ***************************************************************************/
   static QRecord get(String table, String id) throws QException
   {
      return internally(() ->
      {
         GetInput input = new GetInput();
         input.setTableName(table);
         input.setPrimaryKey(id);
         input.setShouldOmitHiddenFields(false);
         input.setTransaction(TRANSACTION.get());
         return new GetAction().execute(input).getRecord();
      });
   }



   /***************************************************************************
    ** Row-level errors must be checked before acknowledging a scan.
    ***************************************************************************/
   static QRecord insert(String table, QRecord record) throws QException
   {
      return internally(() ->
      {
         var output = new InsertAction().execute(new InsertInput().withTableName(table).withTransaction(TRANSACTION.get()).withRecord(record));
         if(output.getRecords() == null || output.getRecords().size() != 1)
         {
            throw new QException("The record could not be saved.");
         }
         QRecord saved = output.getRecords().getFirst();
         check(saved);
         return saved;
      });
   }



   /***************************************************************************
    ** Never expose persistence details or credentials in a client error.
    ***************************************************************************/
   private static void check(QRecord record) throws QException
   {
      if(record.getErrors() != null && !record.getErrors().isEmpty())
      {
         throw new QException("The record could not be saved.");
      }
   }



   /***************************************************************************
    ** Restore the permission scope even when a backend throws.
    ***************************************************************************/
   static <T> T internally(Operation<T> operation) throws QException
   {
      Boolean previous = MobilePermissions.INTERNAL.get();
      MobilePermissions.INTERNAL.set(true);
      try
      {
         return operation.run();
      }
      finally
      {
         if(previous == null)
         {
            MobilePermissions.INTERNAL.remove();
         }
         else
         {
            MobilePermissions.INTERNAL.set(previous);
         }
      }
   }



   /***************************************************************************
    ** QQQ operation with checked failure.
    ***************************************************************************/
   interface Operation<T>
   {
      /***********************************************************************
       ** Execute one internal persistence operation.
       ***********************************************************************/
      T run() throws QException;
   }



   /***************************************************************************
    ** Server-authenticated identity only.
    ***************************************************************************/
   static String userId()
   {
      return QContext.getQSession().getUser().getIdReference();
   }



   /***************************************************************************
    ** Required bounded strings preserve leading zeroes in barcodes.
    ***************************************************************************/
   static String required(Map<String, ?> input, String name, int maximum) throws QException
   {
      String value = optional(input, name, maximum);
      if(value == null || value.isEmpty())
      {
         throw new QBadRequestException(name + " is required.");
      }
      return value;
   }



   /***************************************************************************
    ** Reject non-string and oversized metadata.
    ***************************************************************************/
   static String optional(Map<String, ?> input, String name, int maximum) throws QException
   {
      Object value = input.get(name);
      if(value == null)
      {
         return null;
      }
      if(!(value instanceof String text) || text.length() > maximum)
      {
         throw new QBadRequestException(name + " must be a string of at most " + maximum + " characters.");
      }
      return text;
   }



   /***************************************************************************
    ** An updated app or OS reports new versions after enrollment; copy only
    ** changed, bounded values so scans record the software that produced them.
    ** Absent, null or blank values never erase what enrollment recorded.
    ***************************************************************************/
   static void refreshDeviceInfo(QRecord device, Map<String, ?> input, QRecord changes) throws QException
   {
      for(String name : DEVICE_INFO_FIELDS)
      {
         String value = optional(input, name, 200);
         if(value != null && !value.isBlank() && !value.equals(device.getValueString(name)))
         {
            changes.setValue(name, value);
         }
      }
   }



   /***************************************************************************
    ** Enforce canonical UUIDs before using them as identifiers.
    ***************************************************************************/
   private static String uuid(String value) throws QException
   {
      try
      {
         String canonical = UUID.fromString(value).toString();
         if(!canonical.equalsIgnoreCase(value))
         {
            throw new IllegalArgumentException();
         }
         return canonical;
      }
      catch(IllegalArgumentException e)
      {
         throw new QBadRequestException("A canonical UUID is required.");
      }
   }



   /***************************************************************************
    ** SHA-256 of high-entropy tokens, never plaintext storage.
    ***************************************************************************/
   static String hash(String value)
   {
      try
      {
         return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
      }
      catch(java.security.NoSuchAlgorithmException e)
      {
         throw new IllegalStateException(e);
      }
   }



   /***************************************************************************
    ** Explicit conflict so callers can restart enrollment with a new identity.
    ***************************************************************************/
   public static class EnrollmentConflictException extends QException
   {
      /***********************************************************************
       ** No existing device secret is disclosed or rotated.
       ***********************************************************************/
      public EnrollmentConflictException()
      {
         super("This installation is already enrolled. Recover its credential or enroll a new installation for approval.");
      }
   }
}
