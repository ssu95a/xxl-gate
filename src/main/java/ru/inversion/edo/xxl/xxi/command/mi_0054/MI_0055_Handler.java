package ru.inversion.edo.xxl.xxi.command.mi_0054;

import org.springframework.stereotype.Component;
import ru.inversion.edo.xxl.transport.MiPublisher;
import ru.inversion.edo.xxl.xxi.repo.ReqRepository;

/** Публикует самостоятельный исходящий сигнал ГИС «Антифрод». */
@Component
public class MI_0055_Handler extends Wsp54SignalSendHandler
{
   public MI_0055_Handler(ReqRepository reqRepository, MiPublisher miPublisher, Wsp54SignalRepository repository)
   {
      super(reqRepository, miPublisher, repository, 55, "mi_0055");
   }
}
