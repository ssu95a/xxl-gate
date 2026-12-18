package ru.inversion.edo.xxl.management;

import java.net.URI;
import java.util.regex.Pattern;

/** Извлекает сетевые адреса из настроек, которые могут содержать учётные данные. */
final class StateHealthAddresses
{
   private static final String ORACLE = "jdbc:oracle:thin:";
   private static final String POSTGRES = "jdbc:postgresql:";
   private static final Pattern DATABASE_TARGET = Pattern.compile("[a-zA-Z0-9._,/:\\[\\]-]+");
   private static final Pattern BROKER_ADDRESS = Pattern.compile("[a-zA-Z0-9._:\\[\\]-]+");

   private StateHealthAddresses() {}

   static String databaseTarget(String jdbcUrl)
   {
      if (jdbcUrl == null)
         return null;

      String url = jdbcUrl.split("[?;]", 2)[0];
      String target;
      if (url.startsWith(ORACLE)) {
         int separator = url.lastIndexOf('@');
         target = separator < ORACLE.length() ? "" : url.substring(separator + 1);
      } else if (url.startsWith(POSTGRES)) {
         target = url.substring(POSTGRES.length());
         if (target.startsWith("//")) {
            int path = target.indexOf('/', 2);
            int authorityEnd = path < 0 ? target.length() : path;
            int separator = target.lastIndexOf('@', authorityEnd - 1);
            if (separator >= 2)
               target = "//" + target.substring(separator + 1);
         }
      } else {
         return null;
      }

      return DATABASE_TARGET.matcher(target).matches() ? target : null;
   }

   static String brokerAddress(String value)
   {
      if (value == null)
         return null;
      String address = value.trim();
      return BROKER_ADDRESS.matcher(address).matches() ? address : null;
   }

   static String httpOrigin(String value)
   {
      if (value == null)
         return null;
      try {
         URI uri = URI.create(value);
         String scheme = uri.getScheme();
         if (uri.getHost() == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)))
            return null;
         return scheme + "://" + uri.getHost() + (uri.getPort() < 0 ? "" : ":" + uri.getPort());
      } catch (IllegalArgumentException ignored) {
         return null;
      }
   }
}
