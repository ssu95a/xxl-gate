package ru.inversion.edo.xxl.xxi.command;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.inversion.edo.xxl.xxi.protocol.XXLRequest;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.xxi.repo.InfRepository;
import ru.inversion.edo.xxl.xxi.repo.PInf;
import ru.inversion.edo.xxl.xxi.repo.PReq;
import ru.inversion.edo.xxl.xxi.repo.ReqRepository;
import ru.inversion.tc.TaskContext;

import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * <h5>Собирает runtime-контекст команды XXI -> MI.</h5>
 * <p>
 * Задачи - только чтение:
 * <ul>
 * <li>Загружает PReq из XXI;</li>
 * <li>Валидация данных запроса;</li>
 * <li>загружает PInf;</li>
 * <li>создаёт XxiCommandContext.</li>
 *</ul>
 * Не вызывает:
 *    <pre>take_For_Proc; to_Sent; to_Error</pre>
 */
@Component
@RequiredArgsConstructor
public class XxiCommandContextFactory {

   private final ReqRepository reqRepository;
   private final InfRepository infRepository;

   public XxiCommandContext create( XXLRequest xxlRequest )
   {
      PReq req = reqRepository.getRequest(xxlRequest.getRequestId());
      verifyRequestIdentity( xxlRequest, req );

      PInf inf = infRepository.getInf( req.getInfId() );

      return new XxiCommandContext( xxlRequest, req, inf );
   }

   public XxiCommandContext createForRegisteredRequest(XXLRequest directCommand, long reqId)
   {
      PReq req = reqRepository.getRequest(reqId);
      XXLRequest sendCommand = registeredCommand(directCommand, reqId, req);
      return new XxiCommandContext(sendCommand, req, infRepository.getInf(req.getInfId()));
   }

   /** Читает зарегистрированный запрос и MI_INF в сессии вызывающей стороны. */
   public XxiCommandContext createForRegisteredRequest(TaskContext tc, XXLRequest directCommand, long reqId)
      throws SQLException
   {
      PReq req = reqRepository.getRequest(tc, reqId);
      XXLRequest sendCommand = registeredCommand(directCommand, reqId, req);
      return new XxiCommandContext(sendCommand, req, infRepository.getInf(tc, req.getInfId()));
   }

   private XXLRequest registeredCommand(XXLRequest directCommand, long reqId, PReq req)
   {
      XXLRequest sendCommand = XXLRequest.builder()
            .version(directCommand.getVersion())
            .action(directCommand.getAction())
            .mode(directCommand.getMode())
            .timestamp(directCommand.getTimestamp())
            .callUuid(directCommand.getCallUuid())
            .infId(directCommand.getInfId())
            .requestId(reqId)
            .externalUuid(req.getExternalUuid())
            .correlationId(req.getCorrelationId())
            .build();
      verifyRequestIdentity(sendCommand, req);
      return sendCommand;
   }

   /** Проверка толи пришло из XXI что в БД лежит.
    *  На тот случай если маршрут собьется.
    */
   private void verifyRequestIdentity( XXLRequest request, PReq req )
   {
      Map<String, Object> mismatch = new LinkedHashMap<>();

      if( !Objects.equals( req.getRequestId(), request.getRequestId()) )
      {
         mismatch.put("xml_req_id", request.getRequestId() );
         mismatch.put("xxi_req_id", req.getRequestId() );
      }

      if( !Objects.equals(req.getExternalUuid(), request.getExternalUuid())) {
          mismatch.put("xml_external_uuid", request.getExternalUuid());
          mismatch.put("xxi_external_uuid", req.getExternalUuid());
      }

      if (!Objects.equals(req.getInfId(), request.getInfId())) {
         mismatch.put("xml_inf_id", request.getInfId());
         mismatch.put("xxi_inf_id", req.getInfId());
      }

      if (!Objects.equals(req.getCorrelationId(), request.getCorrelationId())) {
         mismatch.put("xml_correlation_id", request.getCorrelationId());
         mismatch.put("xxi_correlation_id", req.getCorrelationId());
      }

      if (!mismatch.isEmpty()) {
         mismatch.put("req_id", request.getRequestId());
         mismatch.put("call_uuid", request.getCallUuid());

         throw Errors.requestMismatch(request.getRequestId(), mismatch);
      }
   }
}
