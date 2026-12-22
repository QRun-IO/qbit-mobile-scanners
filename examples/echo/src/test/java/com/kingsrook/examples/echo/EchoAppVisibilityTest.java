/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

package com.kingsrook.examples.echo;


import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QPermissionDeniedException;
import com.kingsrook.qqq.backend.core.model.actions.AbstractActionInput;
import com.kingsrook.qqq.backend.core.model.actions.metadata.MetaDataInput;
import com.kingsrook.qqq.backend.core.model.actions.metadata.ProcessMetaDataInput;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunProcessInput;
import com.kingsrook.qqq.backend.core.model.metadata.layout.QAppMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.processes.QProcessMetaData;
import com.kingsrook.qqq.backend.core.model.session.QSession;
import com.kingsrook.qqq.backend.core.model.session.QUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;


/** Navigation does not perform scanning; execution retains approved-device checks. */
class EchoAppVisibilityTest
{
   /** Remove the synthetic session after each test. */
   @AfterEach
   void clear()
   {
      QContext.clear();
   }

   /** Authorized navigation must not require hardware enrollment. */
   @Test
   void authorizedBrowserCanSeeAppWithoutADevice()
   {
      QContext.init(null, new QSession().withUser(new QUser().withIdReference("fake-operator")).withPermissions("echo.use"));
      assertDoesNotThrow(() -> new EchoPermissions().checkPermissionsThrowing(new AbstractActionInput(), new QAppMetaData().withName("echo")));
   }

   /** Navigation remains permission protected. */
   @Test
   void browserWithoutEchoPermissionCannotSeeApp()
   {
      QContext.init(null, new QSession().withUser(new QUser().withIdReference("fake-operator")));
      assertThrows(QPermissionDeniedException.class,
         () -> new EchoPermissions().checkPermissionsThrowing(new AbstractActionInput(), new QAppMetaData().withName("echo")));
   }

   /** Seeing the app never authorizes scanning without an approved device. */
   @Test
   void browserWithoutApprovedDeviceCannotExecuteScanProcess()
   {
      QContext.init(null, new QSession().withUser(new QUser().withIdReference("fake-operator")).withPermissions("echo.use"));
      assertThrows(QPermissionDeniedException.class,
         () -> new EchoPermissions().checkPermissionsThrowing(new RunProcessInput(), new QProcessMetaData().withName("echoPrint")));
   }

   /** Catalog discovery exposes the process without performing its device-bound setup. */
   @Test
   void authorizedBrowserCanDiscoverProcessWithoutADevice()
   {
      QContext.init(null, new QSession().withUser(new QUser().withIdReference("fake-operator")).withPermissions("echo.use"));
      assertDoesNotThrow(() -> new EchoPermissions().checkPermissionsThrowing(new MetaDataInput(), new QProcessMetaData().withName("echoPrint")));
      assertDoesNotThrow(
         () -> new EchoPermissions().checkPermissionsThrowing(new ProcessMetaDataInput(), new QProcessMetaData().withName("echoPrint")));
   }

   /** Catalog discovery still requires Echo permission. */
   @Test
   void browserWithoutPermissionCannotDiscoverProcess()
   {
      QContext.init(null, new QSession().withUser(new QUser().withIdReference("fake-operator")));
      assertThrows(QPermissionDeniedException.class,
         () -> new EchoPermissions().checkPermissionsThrowing(new MetaDataInput(), new QProcessMetaData().withName("echoPrint")));
   }
}

