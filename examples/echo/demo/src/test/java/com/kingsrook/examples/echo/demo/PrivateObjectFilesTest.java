/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

package com.kingsrook.examples.echo.demo;


import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;


/*******************************************************************************
 ** The private object files keep every object under the root, whole and immutable.
 *******************************************************************************/
class PrivateObjectFilesTest
{
   @TempDir
   Path root;



   /***************************************************************************
    ** Small fixed content as a stream.
    ***************************************************************************/
   private static ByteArrayInputStream bytes(String value)
   {
      return new ByteArrayInputStream(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
   }



   /***************************************************************************
    ** Bytes and owner metadata come back exactly; no temporary files remain.
    ***************************************************************************/
   @Test
   void roundTripKeepsBytesAndMetadataAndLeavesNoTemporaryFiles() throws IOException
   {
      PrivateObjectFiles files = new PrivateObjectFiles(root);
      files.create("canonical", "owner/key=1", bytes("^XA^XZ"), 1024, Map.of("sha256", "abc"));
      var stored = files.find("canonical", "owner/key=1").orElseThrow();
      assertEquals(6, stored.size());
      assertArrayEquals("^XA^XZ".getBytes(java.nio.charset.StandardCharsets.UTF_8), Files.readAllBytes(stored.file()));
      assertEquals(Map.of("sha256", "abc"), stored.metadata());
      try(Stream<Path> all = Files.walk(root))
      {
         assertFalse(all.anyMatch(path -> path.getFileName().toString().startsWith(".incoming-")));
      }
   }



   /***************************************************************************
    ** An existing object is never replaced, even by identical bytes.
    ***************************************************************************/
   @Test
   void existingObjectIsNeverReplaced() throws IOException
   {
      PrivateObjectFiles files = new PrivateObjectFiles(root);
      files.create("canonical", "k", bytes("one"), 1024, Map.of());
      assertThrows(FileAlreadyExistsException.class, () -> files.create("canonical", "k", bytes("two"), 1024, Map.of()));
      assertEquals(3, files.find("canonical", "k").orElseThrow().size());
   }



   /***************************************************************************
    ** Oversize content is refused and leaves no object behind.
    ***************************************************************************/
   @Test
   void oversizeContentIsRefusedWithoutAnObject() throws IOException
   {
      PrivateObjectFiles files = new PrivateObjectFiles(root);
      assertThrows(IOException.class, () -> files.create("canonical", "big", bytes("0123456789"), 5, Map.of()));
      assertTrue(files.find("canonical", "big").isEmpty());
   }



   /***************************************************************************
    ** Keys are hashed, so traversal text cannot leave the root or alias another
    ** object, and different buckets never share a key.
    ***************************************************************************/
   @Test
   void keysCannotTraverseOrAlias() throws IOException
   {
      PrivateObjectFiles files = new PrivateObjectFiles(root);
      Path hostile = files.file("canonical", "../../outside\\..\\x");
      assertTrue(hostile.normalize().startsWith(root));
      assertNotEquals(files.file("canonical", "k"), files.file("staging", "k"));
      assertNotEquals(files.file("canonical", "a/b"), files.file("canonical", "a//b"));
      assertThrows(IllegalArgumentException.class, () -> files.file("../canonical", "k"));
      assertThrows(IllegalArgumentException.class, () -> files.file("canonical", ""));
      assertThrows(IllegalArgumentException.class, () -> files.file("canonical", "x".repeat(2049)));
   }



   /***************************************************************************
    ** Dot path segments are not buckets; ordinary names containing dots are.
    ***************************************************************************/
   @Test
   void dotBucketsAreRefusedAndValidBucketsStillWork() throws IOException
   {
      PrivateObjectFiles files = new PrivateObjectFiles(root);
      assertThrows(IllegalArgumentException.class, () -> files.file(".", "k"));
      assertThrows(IllegalArgumentException.class, () -> files.file("..", "k"));
      assertThrows(IllegalArgumentException.class, () -> files.create("..", "k", bytes("x"), 1024, Map.of()));

      assertTrue(files.file("canonical", "k").normalize().startsWith(root.resolve("canonical")));
      assertTrue(files.file("a.b-c_d", "k").normalize().startsWith(root.resolve("a.b-c_d")));
      assertTrue(files.file("..x", "k").normalize().startsWith(root.resolve("..x")));
      files.create("canonical", "k", bytes("ok"), 1024, Map.of("a", "b"));
      assertEquals(Map.of("a", "b"), files.find("canonical", "k").orElseThrow().metadata());
   }



   /***************************************************************************
    ** A stream that, on its first read, reports that its writer is inside the
    ** write path and then waits until the test releases that writer.
    ***************************************************************************/
   private static InputStream gated(String value, CountDownLatch entered, CountDownLatch release)
   {
      ByteArrayInputStream delegate = bytes(value);
      return new InputStream()
      {
         private boolean first = true;



         @Override
         public int read() throws IOException
         {
            gate();
            return delegate.read();
         }



         @Override
         public int read(byte[] buffer, int offset, int length) throws IOException
         {
            gate();
            return delegate.read(buffer, offset, length);
         }



         private void gate() throws IOException
         {
            if(first)
            {
               first = false;
               entered.countDown();
               try
               {
                  if(!release.await(30, TimeUnit.SECONDS))
                  {
                     throw new IOException("Test writer was never released");
                  }
               }
               catch(InterruptedException failure)
               {
                  Thread.currentThread().interrupt();
                  throw new IOException(failure);
               }
            }
         }
      };
   }



   /***************************************************************************
    ** Two adapters over one root write the same key with different bytes and
    ** metadata. Both pass the initial existence check and block in their streams;
    ** the first is released and completes, then the second is released and must
    ** be refused at the final existence check without touching the first's
    ** bytes or metadata (the old code replaced the metadata before failing).
    ***************************************************************************/
   @Test
   void lateSecondWriterIsRefusedAndFirstWritersBytesAndMetadataRemain() throws Exception
   {
      PrivateObjectFiles first = new PrivateObjectFiles(root);
      PrivateObjectFiles second = new PrivateObjectFiles(root);
      CountDownLatch enteredOne = new CountDownLatch(1);
      CountDownLatch enteredTwo = new CountDownLatch(1);
      CountDownLatch releaseOne = new CountDownLatch(1);
      CountDownLatch releaseTwo = new CountDownLatch(1);
      ExecutorService executor = Executors.newFixedThreadPool(2);
      try
      {
         Future<?> one = executor.submit(() ->
         {
            first.create("canonical", "same", gated("content-from-one", enteredOne, releaseOne), 1024, Map.of("writer", "one"));
            return null;
         });
         Future<?> two = executor.submit(() ->
         {
            second.create("canonical", "same", gated("content-from-two-longer", enteredTwo, releaseTwo), 1024, Map.of("writer", "two"));
            return null;
         });

         // both writers are past their initial existence check and blocked in their streams
         assertTrue(enteredOne.await(30, TimeUnit.SECONDS), "first writer should enter the write path");
         assertTrue(enteredTwo.await(30, TimeUnit.SECONDS), "second writer should enter the write path");

         // first finishes completely while second stays blocked
         releaseOne.countDown();
         one.get(30, TimeUnit.SECONDS);
         assertFalse(two.isDone(), "second writer must still be blocked in its stream");

         // second now reaches publication with an object already in place and must refuse
         releaseTwo.countDown();
         ExecutionException failure = assertThrows(ExecutionException.class, () -> two.get(30, TimeUnit.SECONDS));
         assertInstanceOf(FileAlreadyExistsException.class, failure.getCause());

         var stored = first.find("canonical", "same").orElseThrow();
         assertEquals("content-from-one", Files.readString(stored.file()));
         assertEquals(Map.of("writer", "one"), stored.metadata());
         assertEquals(stored.metadata(), second.find("canonical", "same").orElseThrow().metadata());
      }
      finally
      {
         releaseOne.countDown();
         releaseTwo.countDown();
         executor.shutdownNow();
         assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS));
      }

      try(Stream<Path> all = Files.walk(root))
      {
         assertFalse(all.anyMatch(path -> path.getFileName().toString().startsWith(".incoming-")));
      }
   }



   /***************************************************************************
    ** Delete removes the object and its metadata; absent is not an error.
    ***************************************************************************/
   @Test
   void deleteRemovesObjectAndMetadata() throws IOException
   {
      PrivateObjectFiles files = new PrivateObjectFiles(root);
      files.create("canonical", "k", bytes("one"), 1024, Map.of());
      files.delete("canonical", "k");
      files.delete("canonical", "k");
      assertTrue(files.find("canonical", "k").isEmpty());
   }



   /***************************************************************************
    ** The root itself must be an existing absolute directory.
    ***************************************************************************/
   @Test
   void rootMustBeAnExistingAbsoluteDirectory()
   {
      assertThrows(IllegalArgumentException.class, () -> new PrivateObjectFiles(Path.of("relative")));
      assertThrows(IllegalArgumentException.class, () -> new PrivateObjectFiles(root.resolve("missing")));
   }
}
