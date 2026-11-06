/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

package com.kingsrook.examples.echo;


import java.util.HashMap;
import com.kingsrook.qbits.mobilescanners.MobileScannerActions;
import com.kingsrook.qqq.backend.core.actions.processes.BackendStep;
import com.kingsrook.qqq.backend.core.exceptions.QException;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunBackendStepInput;
import com.kingsrook.qqq.backend.core.model.actions.processes.RunBackendStepOutput;


/*******************************************************************************
 ** Ordinary server process steps own setup and loop state. The native client
 ** only renders existing semantic metadata and confirms matching event receipts.
 *******************************************************************************/
public final class EchoSteps
{
   /***************************************************************************
    ** Namespace for independently addressable metadata code references.
    ***************************************************************************/
   private EchoSteps()
   {
   }



   /***************************************************************************
    ** Create server-owned run state before setup, so cancellation also closes a
    ** run whose printer/media selection has not yet been completed.
    ***************************************************************************/
   public static final class Begin implements BackendStep
   {
      /***********************************************************************
       ** The protected framework identity is never read from process values.
       ***********************************************************************/
      @Override
      public void run(RunBackendStepInput input, RunBackendStepOutput output) throws QException
      {
         String run = processId(output);
         EchoConfig.current().service.begin(run);
         output.addValue("echoRunId", run);
      }
   }



   /***************************************************************************
    ** Setup runs once; subsequent scans loop directly back to the scan frontend.
    ***************************************************************************/
   public static final class Start implements BackendStep
   {
      /***********************************************************************
       ** Persist current authorized selection before the first scanner control.
       ***********************************************************************/
      @Override
      public void run(RunBackendStepInput input, RunBackendStepOutput output) throws QException
      {
         String run = null;
         try
         {
            run = boundRun(input, output);
            Integer chosen = copies(input.getValue("copies"));
            int copies = chosen == null ? 1 : chosen;
            EchoConfig.current().service.select(run, input.getValueString("printerId"), input.getValueString("mediaId"), documentId(input.getValue("templateId")), copies);
            output.addValue("copies", copies);
            output.addValue(EchoQBitProducer.WIDGET, new EchoWidget.Data(copies));
         }
         catch(QException failure)
         {
            restorePinnedCopies(run, output);
            recoverable(output, failure);
         }
      }
   }



   /***************************************************************************
    ** Canonical capture precedes generation; saved-scan acknowledgment is delayed
    ** until the print job has a durable acceptance receipt.
    ***************************************************************************/
   public static final class Print implements BackendStep
   {
      /***********************************************************************
       ** Preserve actual type/context and let the same event reconcile failures.
       ***********************************************************************/
      @Override
      public void run(RunBackendStepInput input, RunBackendStepOutput output) throws QException
      {
         String run = null;
         java.util.Map<String, java.io.Serializable> context = null;
         try
         {
            run = boundRun(input, output);
            Integer claimed = copies(input.getValue("copies"));
            context = MobileScannerActions.capture(input, EchoQBitProducer.APP);
            EchoService.Acceptance accepted = EchoConfig.current().service.print(run, context, claimed);
            output.addValue("scanRejected", false);
            output.addValue("rejectedEventId", null);
            output.addValue("rejectionMessage", null);
            output.addValue("scanContext", new HashMap<>(context));
            output.addValue("scanId", context.get("scanId"));
            output.addValue("echoScanId", accepted.scanId());
            output.addValue("acknowledgedEventId", accepted.eventId());
            output.addValue("scanSaved", true);
            output.addValue("printJobId", accepted.printJobId());
            output.addValue("printStatus", "QUEUED");
            output.addValue("copies", accepted.copies());
            output.addValue(EchoQBitProducer.WIDGET, new EchoWidget.Data(accepted.copies()));
            output.getProcessState().setNextStepName("scan");
         }
         catch(EchoScanRejected rejection)
         {
            output.addValue("scanRejected", true);
            output.addValue("rejectedEventId", context.get("eventId"));
            output.addValue("rejectionMessage", rejection.getMessage());
            output.addValue("scanSaved", false);
            for(String name : java.util.List.of("acknowledgedEventId", "scanId", "echoScanId", "printJobId", "printStatus", "scanContext"))
            {
               output.addValue(name, null);
            }
            restorePinnedCopies(run, output);
            output.getProcessState().setNextStepName("scan");
         }
         catch(QException failure)
         {
            restorePinnedCopies(run, output);
            recoverable(output, failure);
         }
      }
   }



   /***************************************************************************
    ** Native Leave/Cancel closes admission without recalling accepted work.
    ***************************************************************************/
   public static final class Cancel implements BackendStep
   {
      /***********************************************************************
       ** Cancellation uses actual server state, never a caller's alternate run.
       ***********************************************************************/
      @Override
      public void run(RunBackendStepInput input, RunBackendStepOutput output) throws QException
      {
         EchoConfig.current().service.close(processId(output));
      }
   }



   /***************************************************************************
    ** An ordinary business refusal (invalid choice, changed document, printer
    ** or authorization problem) is reported to the client as the normal process
    ** error, but must not be thrown out of the step: QQQ replaces the stored
    ** process state with an empty one when step code throws, which drops its
    ** ownership record and then denies every later request, including Leave.
    ** Recording the exception on the output keeps the state, so the operator
    ** can correct the choice, retry the same scan, or leave.
    ***************************************************************************/
   private static void recoverable(RunBackendStepOutput output, QException failure)
   {
      output.setException(failure);
   }



   /***************************************************************************
    ** Strict integer Document id: an integral number, or plain digits from a
    ** legacy text form. Fractions, exponents, blanks and overflow are refused.
    ***************************************************************************/
   static Integer documentId(java.io.Serializable raw) throws QException
   {
      Long value = null;
      if(raw instanceof Integer || raw instanceof Long || raw instanceof Short || raw instanceof Byte)
      {
         value = ((Number) raw).longValue();
      }
      else if(raw instanceof String text && text.matches("[0-9]{1,10}"))
      {
         value = Long.parseLong(text);
      }
      if(value == null || value < 1 || value > Integer.MAX_VALUE)
      {
         throw new QException("Choose an available document for this printer and paper or label size.");
      }
      return value.intValue();
   }



   /***************************************************************************
    ** A refused or invalid value must not linger in the stored process values
    ** and block later, legitimate scans: put the server's own count back.
    ***************************************************************************/
   private static void restorePinnedCopies(String run, RunBackendStepOutput output)
   {
      if(run == null)
      {
         return;
      }
      try
      {
         output.addValue("copies", EchoConfig.current().service.pinnedCopies(run));
      }
      catch(QException unavailable)
      {
         // nothing to restore; the original failure is still reported
      }
   }



   /***************************************************************************
    ** Strict whole-number copies: an integral number or plain digits. Absent or
    ** blank (a cleared optional field) is null, which setup resolves to one and
    ** the scan stage treats as no claim. Fractions, exponents, signs, other types
    ** and out-of-range values are refused rather than coerced.
    ***************************************************************************/
   static Integer copies(java.io.Serializable raw) throws QException
   {
      if(raw == null || raw instanceof String blank && blank.isBlank())
      {
         return null;
      }
      Long value = null;
      if(raw instanceof Integer || raw instanceof Long || raw instanceof Short || raw instanceof Byte)
      {
         value = ((Number) raw).longValue();
      }
      else if(raw instanceof String text && text.matches("[0-9]{1,6}"))
      {
         value = Long.parseLong(text);
      }
      if(value == null || value < 1 || value > EchoService.MAXIMUM_COPIES)
      {
         throw new QException("Copies per scan must be a whole number from 1 to " + EchoService.MAXIMUM_COPIES + ".");
      }
      return value.intValue();
   }



   /***************************************************************************
    ** Protect the printer/media run from substitution by the same signed-in user.
    ***************************************************************************/
   private static String boundRun(RunBackendStepInput input, RunBackendStepOutput output) throws QException
   {
      String actual = processId(output);
      if(!actual.equals(input.getValueString("echoRunId")))
      {
         throw new QException("Echo run does not match this process. Leave Echo and reopen it.");
      }
      return actual;
   }



   /***************************************************************************
    ** Require the framework's protected session/process binding before using ID.
    ***************************************************************************/
   private static String processId(RunBackendStepOutput output) throws QException
   {
      var access = output.getProcessState().getStateAccess();
      if(access == null)
      {
         throw new QException("Echo requires protected native process state.");
      }
      return access.requireCurrentProcessUUID(EchoQBitProducer.PROCESS);
   }
}
