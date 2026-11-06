/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

package com.kingsrook.examples.echo;


import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;


/*******************************************************************************
 ** Published centered GS1 scenes retain the same data and placement contract.
 *******************************************************************************/
class EchoCenteredLabelTest
{
   static final String SCENE = """
      {"schema":"qqq-zpl-scene/1","elements":[
        {"type":"barcode","symbology":"gs1-128","valuePath":"/record/rendererValue","quiet":10,"x":36,"y":36,
         "fit":{"widthMicrons":95504,"heightMicrons":16000},"align":"center"},
        {"type":"rasterText","valuePath":"/record/humanReadable","x":36,"y":206,"fontAsset":"forge-echo-abel-regular",
         "fontSize":44,"width":1128,"height":58,"align":"center"}]}
      """;



   /** Both renderer-supported human-readable element forms are admitted. */
   @Test
   void centeredRasterAndLegacyTextAreBothGs1Documents()
   {
      assertEquals(EchoPrintingDestinations.SceneMode.GS1, EchoPrintingDestinations.sceneMode(SCENE));
      assertEquals(EchoPrintingDestinations.SceneMode.GS1, EchoPrintingDestinations.sceneMode(SCENE.replace("rasterText", "text")));
   }



   /** Text remains derived from GS1 data and below the barcode origin. */
   @Test
   void wrongHumanReadableBindingOrPlacementStillRefuses()
   {
      for(String type : java.util.List.of("text", "rasterText"))
      {
         JSONObject wrong = new JSONObject(SCENE.replace("rasterText", type));
         wrong.getJSONArray("elements").getJSONObject(1).put("valuePath", "/record/barcode");
         assertNull(EchoPrintingDestinations.sceneMode(wrong.toString()));
         for(int y : java.util.List.of(35, 36))
         {
            JSONObject above = new JSONObject(SCENE.replace("rasterText", type));
            above.getJSONArray("elements").getJSONObject(1).put("y", y);
            assertNull(EchoPrintingDestinations.sceneMode(above.toString()));
         }
      }
   }



   /** Raster text never relaxes the barcode binding or bounded fit requirement. */
   @Test
   void barcodeBindingAndFitRemainMandatory()
   {
      assertNull(EchoPrintingDestinations.sceneMode(SCENE.replace("/record/rendererValue", "/record/barcode")));
      JSONObject scene = new JSONObject(SCENE);
      scene.getJSONArray("elements").getJSONObject(0).remove("fit");
      assertNull(EchoPrintingDestinations.sceneMode(scene.toString()));
   }



   /** Human-readable stock dimensions preserve native profile identities. */
   @Test
   void readableStockNamesPreserveIdentityAndBothResolutions() throws Exception
   {
      assertEquals("4 × 1 in label · 300 dpi", label("4 x 1", 101600, 25400, 300, 300));
      assertEquals("4 × 1 in label · 300 dpi", label("Windows queue default (101.6 × 25.4 mm, 300 × 300 DPI)", 101600, 25400, 300, 300));
      assertEquals("100 × 50 mm label · 203 dpi", label("100 x 50 mm", 100000, 50000, 203, 203));
      assertEquals("Shipping · 4 × 1 in label · 300 × 600 dpi", label("Shipping", 101600, 25400, 300, 600));
   }



   /** Build one synthetic printer profile using the existing owner wire schema. */
   private static String label(String name, int width, int height, int dpiX, int dpiY) throws Exception
   {
      JSONObject profile = new JSONObject().put("id", "synthetic-media").put("revision", "a".repeat(64)).put("name", name)
         .put("widthMicrons", width).put("heightMicrons", height).put("dpiX", dpiX).put("dpiY", dpiY)
         .put("source", "WINDOWS_QUEUE_DEFAULT").put("applyMode", "DRIVER_DEFAULT");
      var choice = EchoPrintingDestinations.choices(new org.json.JSONArray().put(profile).toString()).getFirst();
      assertEquals("synthetic-media", choice.id());
      return choice.label();
   }
}
