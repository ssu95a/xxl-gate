package ru.inversion.edo.xxl.xxi.print;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.function.IntConsumer;

/** Точка входа дочерней JVM. Классы печати загружаются из переданного classpath. */
public final class DogPrintRenderer {
    private DogPrintRenderer() {}

    public static void main(String[] args) throws Throwable {
        if (args.length != 4) {
            throw new IllegalArgumentException("Expected arguments: spool charset template pdf");
        }

        try {
            Path spool = Path.of(args[0]);
            Charset charset = Charset.forName(args[1]);
            Path template = Path.of(args[2]);
            Path pdf = Path.of(args[3]);
            render(spool, charset, template, pdf);
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            for (Throwable cleanupFailure : failure.getSuppressed()) {
                cause.addSuppressed(cleanupFailure);
            }
            throw cause;
        }
    }

    private static void render(Path spool, Charset charset, Path template, Path pdf) throws Exception {
        byte[] word = buildWord(readSpool(spool, charset, template), template);
        if (word == null || word.length == 0) {
            throw new IllegalStateException("ReportBuilder returned an empty document");
        }

        Class<?> documentType = Class.forName("com.spire.doc.Document");
        Class<?> formatType = Class.forName("com.spire.doc.FileFormat");
        Object document = documentType.getConstructor().newInstance();
        try (AutoCloseable close = () -> documentType.getMethod("close").invoke(document);
             var input = new ByteArrayInputStream(word);
             var output = Files.newOutputStream(pdf, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            documentType.getMethod("loadFromStream", InputStream.class, formatType)
                    .invoke(document, input, formatType.getField("Auto").get(null));
            documentType.getMethod("saveToStream", OutputStream.class, formatType)
                    .invoke(document, output, formatType.getField("PDF").get(null));
        }
    }

    private static byte[] buildWord(String input, Path template) throws Exception {
        Class<?> builderType = Class.forName("ru.inversion.altreports.ReportBuilder");
        Object builder = builderType.getConstructor().newInstance();
        Object result = builderType.getMethod("build", String.class, File.class, IntConsumer.class)
                .invoke(builder, input, template.toFile(), (IntConsumer) progress -> {});
        return (byte[]) result.getClass().getMethod("getData").invoke(result);
    }

    private static String readSpool(Path spool, Charset charset, Path template) throws Exception {
        // Формат заголовка совпадает с ap_report и проверенной headless-пробой.
        StringBuilder input = new StringBuilder()
                .append('\u0012').append('\u000c').append('A').append('\u0012')
                .append(template.getFileName()).append('\u0012').append("\r\n");
        try (var reader = Files.newBufferedReader(spool, charset)) {
            if (!"\u0012\u000c".equals(reader.readLine())) {
                throw new IllegalArgumentException("Invalid report spool header");
            }
            String line;
            while ((line = reader.readLine()) != null) {
                input.append(line).append("\r\n");
            }
        }
        return input.toString();
    }
}
