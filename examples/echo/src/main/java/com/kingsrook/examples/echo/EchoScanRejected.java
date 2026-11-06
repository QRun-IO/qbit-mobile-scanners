/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

package com.kingsrook.examples.echo;


import com.kingsrook.qqq.backend.core.exceptions.QException;


/*******************************************************************************
 ** Only deterministic pre-print barcode/document incompatibility uses this type.
 *******************************************************************************/
final class EchoScanRejected extends QException
{
   /***************************************************************************
    ** The message contains guidance, never a scanned payload.
    ***************************************************************************/
   EchoScanRejected(String message)
   {
      super(message);
   }
}
