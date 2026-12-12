package ru.inversion.edo.xxl.mi.business.handlers;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.mi.business.MiBusinessRequest;
import ru.inversion.edo.xxl.mi.business.MiBusinessRequestHandler;
import ru.inversion.edo.xxl.mi.business.MiBusinessResult;
import ru.inversion.edo.xxl.xxi.command.mi_0600.MI_0600_IncomingRepository;

import java.util.Map;
import java.util.Set;


/**
 * ВС 602/604/612, MI -> XXL -> БД.
 * Регистрирует входящий ZIP для выдачи бизнес-модулю из MI_0600.
 */
@Component
@RequiredArgsConstructor
public class Handler_600 implements MiBusinessRequestHandler
{
   private static final Set<Integer> INF_IDS = Set.of( 602, 604, 612 );

   private final MI_0600_IncomingRepository repository;

   /** Входящие ВС с общим контрактом ZIP. */
   @Override
   public Set<Integer> infIds()
   {
      return INF_IDS;
   }


   /** Направляет ZIP в БД и возвращает REQ_ID, ITM_ID и число файловых записей. */
   @Override
   public MiBusinessResult handle( MiBusinessRequest request )
   {
      if( request == null )
         throw Errors.miBusinessPayloadBadFormat( "MI_0600 business request is null", Map.of() );

      Integer infId = request.infId();

      if( infId == null || !INF_IDS.contains(infId) )
         throw Errors.miBusinessPayloadBadFormat( "MI_0600 unsupported incoming infId", request.dump() );

      var created = repository.createIncomingRequest(request);
      return MiBusinessResult.success(
         request.requestId(),
         MiBusinessResult.CODE_SUCCESS,
         "MI_0600 files received",
         Map.of(
            "req_id", created.reqId(),
            "itm_id", created.itmId(),
            "files_count", created.fileCount()
         ),
         Map.of()
      );
   }
}
