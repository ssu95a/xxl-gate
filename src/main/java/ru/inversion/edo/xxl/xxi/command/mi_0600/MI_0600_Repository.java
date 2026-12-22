package ru.inversion.edo.xxl.xxi.command.mi_0600;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.transport.PayloadDto;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;
import ru.inversion.utils.U;
import ru.inversion.utils.io.RawBAOS;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * ВС 601/603/611, БД -> XXL.
 * Читает зарегистрированный ZIP из MI_0600.BZIP_DATA по REQ_ID для отправки в MI.
 */
@Repository
@RequiredArgsConstructor
public class MI_0600_Repository
{
   private static final String PREPARE_PAYLOAD_OPERATION = "MI_0600.preparePayload";
   private static final String ZIP_MEDIA_TYPE = "application/zip";

   /**
    * Ограничение объёма ZIP при чтении для транспорта.
    */
   private static final int MAX_TRANSPORT_ZIP_BYTES = 128 * 1024 * 1024;

   private final XxiRepositoryExecutor db;

   /** Ограничивает число записанных байтов до выделения дополнительной памяти. */
   private static final class BoundedOutputStream extends FilterOutputStream
   {
      private final long maxBytes;
      private long written;

      /** Задаёт общий лимит записи в буфер ZIP. */
      BoundedOutputStream(OutputStream delegate, long maxBytes) {
         super(delegate);
         this.maxBytes = maxBytes;
      }

      /** Проверяет остаток лимита перед записью байта. */
      @Override public void write(int b) throws IOException {
         if (written >= maxBytes)
            throw new IOException("MI_0600 ZIP/XML size limit exceeded (" + maxBytes + " bytes)");
         out.write(b);
         written++;
      }

      /** Проверяет границы блока и общий лимит перед записью. */
      @Override public void write(byte[] b, int offset, int length) throws IOException {
         Objects.checkFromIndexSize(offset, length, b.length);
         if (length > maxBytes - written)
            throw new IOException("MI_0600 ZIP/XML size limit exceeded (" + maxBytes + " bytes)");
         out.write(b, offset, length);
         written += length;
      }
   }

   /**
    * Читает ровно один непустой ZIP по REQ_ID.
    * ZIP хранится в БД и передаётся транспорту как byte[] без файлового I/O.
    */
   public PayloadDto preparePayload(long reqId, Map<String,Object> headers )
   {
      return db.execute( PREPARE_PAYLOAD_OPERATION,
            U.toMap("param_keys", List.of("req_id"), "param_count", 1),
            tc -> {
             try( PreparedStatement ps =
                     tc.getConnection().
                        prepareStatement("""
                            SELECT m.bzip_data, m.czip_name, m.external_uuid AS item_uuid
                              FROM xxi.mi_0600 m
                             WHERE m.req_id = ?
                            """)
             )
               {
                  ps.setLong(1, reqId);

                  try( ResultSet rs = ps.executeQuery() )
                  {
                     if( !rs.next() )
                         throw Errors.payloadBuildFailed("MI_0600 item не найден для request", null, U.toMap("req_id", reqId));

                     byte[] zipData;
                     try (InputStream stream = rs.getBinaryStream(1))
                     {
                        if( stream == null)
                            throw Errors.payloadBuildFailed("MI_0600 ZIP payload отсутствует", null, U.toMap("req_id", reqId));
                        zipData = readBinaryLimited(stream, MAX_TRANSPORT_ZIP_BYTES);
                     }

                     if(zipData.length == 0)
                        throw Errors.payloadBuildFailed("MI_0600 ZIP payload пуст", null, U.toMap("req_id", reqId));

                     if( headers != null )
                     {
                        headers.put("attachmentFileName",rs.getString(2) );
                        headers.put("businessPayload","{\"items\":[{\"itemUUID\":\"XXX\"}]}".replace( "XXX", rs.getString(3) ));
                        headers.put("businessPayloadMimeType","application/json");
                     }

                     if( rs.next() )
                         throw Errors.payloadBuildFailed("Для MI_0600 request найдено более одного item", null, U.toMap("req_id", reqId));

                     return new PayloadDto( ZIP_MEDIA_TYPE, zipData, zipData.length );
                  }
               }
               catch (IOException failure) {
                  throw Errors.payloadBuildFailed("MI_0600 ZIP payload не удалось прочитать или превышен лимит памяти", failure, U.toMap("req_id", reqId));
               }
               catch (SQLException failure) {
                  throw Errors.dbError(PREPARE_PAYLOAD_OPERATION, failure, U.toMap("req_id", reqId));
               }
            }
         );
   }


   /** Читает BLOB в память с лимитом фактического объёма. */
   private static byte[] readBinaryLimited( InputStream in, int maxBytes ) throws IOException
   {
      final RawBAOS result = new RawBAOS();

      try( OutputStream bounded = new BoundedOutputStream(result, maxBytes) ) {
           in.transferTo(bounded);
      }

      return result.buf();
   }
}
