/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

package com.kingsrook.qbits.mobilescanners;


import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.middleware.javalin.specs.extensions.MiddlewareSpecExtensionsMetaData;
import com.kingsrook.qqq.middleware.javalin.specs.v1.MiddlewareVersionV1;
import com.kingsrook.qqq.middleware.javalin.tools.UiApiContract;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;


/*******************************************************************************
 ** Deterministic published contract, compatibility baseline and registration.
 *******************************************************************************/
class MobileScannersApiContractTest
{
   /***************************************************************************
    ** Regeneration is explicit; ordinary builds detect drift and breaking edits.
    ***************************************************************************/
   @Test
   void committedContractMatchesRegisteredSpecs() throws Exception
   {
      var extension = MobileScannersUiApi.extension();
      var version = new MiddlewareVersionV1();
      String generated = UiApiContract.generateExtensionYaml(version, extension);
      Path contract = Path.of("src/main/resources/openapi/qqq-v1/mobile-scanners.yaml");
      Path baseline = Path.of("src/test/resources/openapi/mobile-scanners-1.0.0.yaml");
      if(Boolean.getBoolean("mobile.openapi.update"))
      {
         Files.createDirectories(contract.getParent());
         Files.writeString(contract, generated);
      }
      if(Boolean.getBoolean("mobile.openapi.initializeBaseline") && !Files.exists(baseline))
      {
         Files.createDirectories(baseline.getParent());
         Files.writeString(baseline, generated);
      }
      assertEquals(java.util.List.of(), UiApiContract.check(generated, Files.readString(contract), Files.readString(baseline), 1,
         "mvnw.cmd -Dtest=MobileScannersApiContractTest -Dmobile.openapi.update=true test"));
      Path sessionBaseline = Path.of("src/test/resources/openapi/mobile-scanners-1.1.0.yaml");
      if(Boolean.getBoolean("mobile.openapi.initializeSessionBaseline") && !Files.exists(sessionBaseline))
      {
         Files.writeString(sessionBaseline, generated);
      }
      assertEquals(java.util.List.of(), UiApiContract.check(generated, Files.readString(contract), Files.readString(sessionBaseline), 1, "Regenerate the current extension contract."));
      var model = version.generateExtensionOpenAPIModel("qqq", extension);
      assertEquals(Set.of("/qqq/v1/qbit/mobile-scanners/branding", "/qqq/v1/qbit/mobile-scanners/status",
         "/qqq/v1/qbit/mobile-scanners/devices/enroll", "/qqq/v1/qbit/mobile-scanners/devices/current",
         "/qqq/v1/qbit/mobile-scanners/sessions/heartbeat", "/qqq/v1/qbit/mobile-scanners/sessions/current/end",
         "/qqq/v1/qbit/mobile-scanners/sessions/current/screen"), model.getPaths().keySet());
      assertTrue(model.getComponents().getSchemas().keySet().stream().allMatch(name -> name.startsWith("MobileScanners") || name.equals("BasicErrorResponseV1")));
      for(String schema : MobileScannersSchemas.components().keySet())
      {
         assertTrue(model.getComponents().getSchemas().containsKey(schema), schema);
      }
      assertEquals(7, extension.getSpecs().size());
      assertEquals("1.6.0", extension.getSemanticVersion());
      for(String previous : java.util.List.of("1.4.0", "1.5.0", "1.6.0"))
      {
         assertEquals(java.util.List.of(), UiApiContract.check(generated, Files.readString(contract), Files.readString(Path.of("src/test/resources/openapi/mobile-scanners-" + previous + ".yaml")), 1,
            "Regenerate the current extension contract."));
      }
      var heartbeatRequest = model.getComponents().getSchemas().get("MobileScannersHeartbeatRequestV1");
      for(String optional : MobileService.DEVICE_INFO_FIELDS)
      {
         assertTrue(heartbeatRequest.getProperties().containsKey(optional), optional);
         assertEquals(200, heartbeatRequest.getProperties().get(optional).getMaxLength(), optional);
         assertFalse(generated.contains("- \"" + optional + "\""), optional + " must stay optional, never a required key.");
      }
      var scanEvent = model.getComponents().getSchemas().get("MobileScannersScanEventV1");
      var scanContext = model.getComponents().getSchemas().get("MobileScannersScanContextV1");
      for(String optional : java.util.List.of("aimIdentifier", "rawDataBase64"))
      {
         assertTrue(scanEvent.getProperties().containsKey(optional), optional);
         assertTrue(scanContext.getProperties().containsKey(optional), optional);
         assertFalse(generated.contains("- \"" + optional + "\""), optional + " must stay optional, never a required key.");
      }
      assertEquals(3, scanEvent.getProperties().get("aimIdentifier").getMaxLength());
      assertEquals(10924, scanEvent.getProperties().get("rawDataBase64").getMaxLength());
      assertTrue(generated.contains("rawDataBase64"));
      assertTrue(generated.contains("aimIdentifier"));
      assertTrue(generated.contains("mobileScannersEnrollDevice"));
      assertTrue(generated.contains("X-QQQ-Device-Token"));
      assertTrue(generated.contains("acknowledgedEventId"));
      assertTrue(generated.contains("acknowledgmentLabel"));
      assertTrue(generated.contains("manualEntryEnabled"));
   }



   /***************************************************************************
    ** Re-registering replaces the same extension, never adds duplicate routes.
    ***************************************************************************/
   @Test
   void registrationIsStable()
   {
      QInstance instance = new QInstance();
      MobileScannersUiApi.register(instance);
      MobileScannersUiApi.register(instance);
      assertEquals(Set.of("mobile-scanners"), MiddlewareSpecExtensionsMetaData.of(instance).getExtensions().keySet());
      assertEquals("/qbit/mobile-scanners", MobileScannersUiApi.extension().getEffectivePathPrefix());
   }
}
