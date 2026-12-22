package com.example;

import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import java.util.Properties;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ConsumerTest
{
   @Test void loadsPublishedArtifacts() throws Exception
   {
      assertTrue(QInstance.class.getProtectionDomain().getCodeSource().getLocation()
         .getPath().endsWith("/qqq-backend-core/4.3.1/qqq-backend-core-4.3.1.jar"));
      Class<?> type = Class.forName("com.kingsrook.qbits.mobilescanners.MobileScannersQBitProducer");
      var source = type.getProtectionDomain().getCodeSource().getLocation();
      assertTrue(source.getPath().endsWith("/qbit-mobile-scanners/0.6.0/qbit-mobile-scanners-0.6.0.jar"));
      try(JarFile jar = new JarFile(new java.io.File(source.toURI())))
      {
         var props = new Properties();
         try(var input = jar.getInputStream(jar.getJarEntry("META-INF/maven/com.kingsrook.qbits/qbit-mobile-scanners/pom.properties")))
         {
            props.load(input);
         }
         assertEquals("com.kingsrook.qbits", props.getProperty("groupId"));
         assertEquals("qbit-mobile-scanners", props.getProperty("artifactId"));
         assertEquals("0.6.0", props.getProperty("version"));
      }
   }
}
