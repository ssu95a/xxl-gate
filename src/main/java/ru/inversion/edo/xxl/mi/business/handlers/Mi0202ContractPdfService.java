package ru.inversion.edo.xxl.mi.business.handlers;

import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;
import ru.inversion.edo.xxl.error.Errors;
import ru.inversion.edo.xxl.xxi.print.DogPrintRepository;
import ru.inversion.edo.xxl.xxi.print.DogPrintService;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Map;
import java.util.stream.IntStream;

/** ВС 202 — находит договор по ITM_ID, сохраняет результат первой печати в MI_0202. */
@Service
@RequiredArgsConstructor
public final class Mi0202ContractPdfService {

    private static final String PROPERTY_PREFIX = "xxl.mi-0202.print.";
    private static final String OPERATION = "MI_0202.get_Contract_Pdf";

    private final Repository_202  repository;
    private final DogPrintService printer;
    private final Environment     environment;
    private final ResourceLoader  resources;

    private final Object[] printLocks = IntStream.range(0, 32).mapToObj(index -> new Object()).toArray();

    /** Возвращает PDF из MI_0202. При первой печати сохраняет файл до возврата потока. */
    public InputStream getOrCreate(long itemId)
    {
        if( itemId <= 0 )
            throw new IllegalArgumentException("Недопустимый ITM_ID для печати договора ВС 202: " + itemId );

        final Object printLock = printLocks[Math.floorMod(Long.hashCode(itemId), printLocks.length)];

        synchronized (printLock)
        {
            var contract = repository.findContractPdf(itemId);

            if( contract == null )
                throw printFailure( itemId, "В MI_0202 не найдена строка для печати договора ВС 202" );

            if( contract.content() != null )
                return contract.content();

            if( contract.created() )
                throw printFailure( itemId, "PDF договора ВС 202 отсутствует, хотя дата печати сохранена" );

            if( contract.dogId() <= 0 )
                throw printFailure(itemId, "В MI_0202 отсутствует DOG_ID для печати договора ВС 202");

            saveNewPdf( itemId, contract );

            // Если PDF успел сохранить другой экземпляр XXL, возвращаем сохранённый им файл.
            var stored = repository.findContractPdf(itemId);
            if( stored == null || stored.content() == null )
                throw printFailure( itemId, "Не удалось получить сохранённый PDF договора ВС 202");

            return stored.content();
        }
    }

    /** */
    private void saveNewPdf( long itemId, Repository_202.ContractPdf contract )
    {
        Map<String, Object> context
            = Map.of("inf_id", 202, "itm_id", itemId, "dog_id", contract.dogId(), "operation", OPERATION );

        DogPrintRepository printRepository;

        int timeout;

        try {

            timeout = Integer.parseInt( environment.getProperty(PROPERTY_PREFIX + "timeout-seconds", "120") );

            printRepository = new DogPrintRepository (
                xmlResource("dog-xml"),
                xmlResource("config-xml"),
                xmlResource("cursor-xml"),
                repository::readTemplatePath
            );

        } catch (IllegalArgumentException | IllegalStateException | IOException failure) {
            throw Errors.config("Некорректная конфигурация печати договора ВС 202", failure, context);
        }

        try (var pdf = printer.print(contract.dogId(), printRepository, timeout))
        {
            repository.saveContractPdf( itemId, contract, pdf.content(), pdf.size() );
        } catch (IOException failure) {
            throw Errors.payloadBuildFailed("Не удалось закрыть поток PDF договора ВС 202", failure, context);
        }
    }

    /** */
    private URL xmlResource(String name) throws IOException
    {
        String location = environment.getRequiredProperty(PROPERTY_PREFIX + name);
        var resource = resources.getResource(location);

        if( !resource.exists() )
            throw new IOException("XML печати не найден: " + resource.getDescription());

        return resource.getURL();
    }

    /** */
    private static RuntimeException printFailure(long itemId, String message) {
        return Errors.payloadBuildFailed (
            message, null,
            Map.of("inf_id", 202, "itm_id", itemId, "operation", OPERATION)
        );
    }
}
