package ru.inversion.edo.xxl.xxi.command.mi_0600;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import ru.inversion.datacall.IDataCall;
import ru.inversion.datacall.SQLCallBuilder;
import ru.inversion.dataset.ParametersByName;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.transport.PayloadDto;
import ru.inversion.edo.xxl.util.Attrs;
import ru.inversion.edo.xxl.xxi.db.XxiRepositoryExecutor;
import ru.inversion.tc.TaskContext;
import ru.inversion.utils.U;
import ru.inversion.utils.io.RawBAOS;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.zip.ZipException;

/** Доступ к архивам MI_0600. */
@Repository
@RequiredArgsConstructor
public class MI_0600_Repository
{
   public record CreateResult(long reqId, long itmId, boolean existing) { }

   private static final URL DEF_XML = MI_0600_Repository.class.getResource("plsql/def.xml");
   private static final String CREATE_CALL_NAME = "MI_0600.create_Request";
   private static final String PREPARE_PAYLOAD_OPERATION = "MI_0600.preparePayload";
   private static final String ZIP_MEDIA_TYPE = "application/zip";

   private static final int RET_OK = 0;
   private static final int RET_EXISTS = 4;

   /**
    * Ограничение объёма ZIP при чтении для транспорта.
    */
   private static final int MAX_TRANSPORT_ZIP_BYTES = 128 * 1024 * 1024;

   private final XxiRepositoryExecutor db;

   static void validateZipEntryName(String name) throws ZipException
   {
      if (name == null || name.isBlank() || name.length() > 300 ||
            name.equals(".") || name.equals("..") ||
            name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 ||
            name.indexOf('\0') >= 0)
         throw new ZipException("MI_0600 unsafe ZIP filename: " + name);
   }

   static Attrs createZipParameters(
         int infId, String zipName, InputStream zipData, Number zipSize,
         List<String> names)
   {
      return Attrs.create()
            .put("inf_id", infId)
            .put("zip_name", zipName)
            .putSensitive("zip_data", zipData)
            .put("zip_size", zipSize)
            .put("zip_files_count", names.size())
            .put("file_names", names)
            .put("original_request_uuid", null)
            .put("message_uuid", null)
            .put("ctaxreq_id", null)
            .put("create_type", 0);
   }

   /** Ограничивает число записанных байтов до выделения дополнительной памяти. */
   private static final class BoundedOutputStream extends FilterOutputStream
   {
      private final long maxBytes;
      private long written;

      BoundedOutputStream(OutputStream delegate, long maxBytes) {
         super(delegate);
         this.maxBytes = maxBytes;
      }

      @Override public void write(int b) throws IOException {
         if (written >= maxBytes)
            throw new IOException("MI_0600 ZIP/XML size limit exceeded (" + maxBytes + " bytes)");
         out.write(b);
         written++;
      }

      @Override public void write(byte[] b, int offset, int length) throws IOException {
         Objects.checkFromIndexSize(offset, length, b.length);
         if (length > maxBytes - written)
            throw new IOException("MI_0600 ZIP/XML size limit exceeded (" + maxBytes + " bytes)");
         out.write(b, offset, length);
         written += length;
      }
   }

   static void rollbackWithSuppressed(TaskContext tc, Exception failure)
   {
      try {
         tc.rollback();
      }
      catch (Exception rollbackFailure) {
         failure.addSuppressed(rollbackFailure);
      }
   }

   /**
    * ZIP хранится в БД и передаётся транспорту как byte[] без файлового I/O.
    */
   public PayloadDto preparePayload(long reqId)
   {
      return db.execute( PREPARE_PAYLOAD_OPERATION,
            U.toMap("param_keys", List.of("req_id"), "param_count", 1),
            tc -> {

             try( PreparedStatement ps = tc.getConnection().prepareStatement("select bzip_data from xxi.mi_0600 where req_id = ?") )
               {
                  ps.setLong(1, reqId);

                  try( ResultSet rs = ps.executeQuery() )
                  {
                     if( !rs.next() )
                         throw Errors.payloadBuildFailed("MI_0600 item не найден для request", null, U.toMap("req_id", reqId));

                     byte[] zipData;
                     try (InputStream stream = rs.getBinaryStream("bzip_data"))
                     {
                        if( stream == null)
                            throw Errors.payloadBuildFailed("MI_0600 ZIP payload отсутствует", null, U.toMap("req_id", reqId));
                        zipData = readBinaryLimited(stream, MAX_TRANSPORT_ZIP_BYTES);
                     }

                     if(zipData.length == 0)
                        throw Errors.payloadBuildFailed("MI_0600 ZIP payload пуст", null, U.toMap("req_id", reqId));

                     if(rs.next())
                        throw Errors.payloadBuildFailed("Для MI_0600 request найдено более одного item", null, U.toMap("req_id", reqId));

                     return new PayloadDto(ZIP_MEDIA_TYPE, zipData, zipData.length);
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


   /** */
   private static byte[] readBinaryLimited( InputStream in, int maxBytes ) throws IOException
   {
      final RawBAOS result = new RawBAOS();

      try( OutputStream bounded = new BoundedOutputStream(result, maxBytes) ) {
           in.transferTo(bounded);
      }

      return result.buf();
   }

   /**
    * Внутренняя регистрация без COMMIT и ROLLBACK. Транзакцией владеет вызывающий код.
    */
   static CreateResult callCreateRequestNoCommit( TaskContext tc, ParametersByName args)
   {
      try( IDataCall call = SQLCallBuilder.NEW(tc).url(DEF_XML).name(CREATE_CALL_NAME).callBackParameters(args).build().execute() ) {

         Integer retCode = call.getReturnValue();
         String retInfo = call.get("ret_info");
         Long itmId = call.get("itm_id");
         Long reqId = call.get("req_id");

         if( retCode == null || (retCode != RET_OK && retCode != RET_EXISTS) )
             throw Errors.xxiCallFailed(CREATE_CALL_NAME, 0L, U.nvl(retCode, -1), retInfo, null);

         if( reqId == null )
             throw Errors.xxiCallFailed(CREATE_CALL_NAME, 0L, retCode, "out parameter 'req_id' is null", null);

         if( itmId == null )
             throw Errors.xxiCallFailed(CREATE_CALL_NAME, 0L, retCode, "out parameter 'itm_id' is null", null);

         return new CreateResult(reqId, itmId, retCode == RET_EXISTS);
      }
   }
}
