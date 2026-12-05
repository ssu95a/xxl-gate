package ru.inversion.edo.xxl.xxi.command.mi_0600;

import javax.persistence.*;

/**
 * Настройки вида сведений MI_0600.
 *
 * Источник настроек: MI_INF и MI_PRP. Конфигурация исходящего захвата
 * не дублируется в application.yml или Spring Environment.
 *
 * Если CAPTURE_PREDICATE отсутствует, захват документов для вида
 * сведений не выполняется, даже если ENABLED=1.
 */
@Entity(name = "InfConfig")
@NamedNativeQueries(
        value = {
         @NamedNativeQuery(
            name = "InfConfig.pg",
            query= """
               SELECT i.inf_id,
                      MI_prp.get_Inf_Property(i.inf_id, 'ENABLED', '1') AS enabled,
                      MI_prp.get_Inf_Property(i.inf_id, 'CAPTURE_PREDICATE', NULL) AS capture_predicate,
                      MI_prp.get_Inf_Property(i.inf_id, 'CAPTURE_MAX_FILES', '10')::numeric AS capture_max_files,
                      MI_prp.get_Inf_Property(i.inf_id, 'CAPTURE_MAX_XML_BYTES', '33554432')::numeric AS capture_max_xml_bytes,
                      MI_prp.get_Inf_Property(i.inf_id, 'CAPTURE_MAX_ZIP_BYTES', '33554432')::numeric AS capture_max_zip_bytes,
                      MI_prp.get_Inf_Property(i.inf_id, 'CAPTURE_MAX_BATCHES', '10')::numeric AS capture_max_batches
                 FROM xxi.mi_inf i
                WHERE i.wsp_id = 600
               """
         ),

       @NamedNativeQuery(
               name = "InfConfig",
               query = """
        SELECT i.INF_ID,
               TO_NUMBER(MI_Prp.get_Inf_Property(
                   i.INF_ID, 'ENABLED', '1'))                 AS enabled,
               MI_Prp.get_Inf_Property(
                   i.INF_ID, 'CAPTURE_PREDICATE', NULL)       AS capture_predicate,
               TO_NUMBER(MI_Prp.get_Inf_Property(
                   i.INF_ID, 'CAPTURE_MAX_FILES', '10'))      AS capture_max_files,
               TO_NUMBER(MI_Prp.get_Inf_Property(
                   i.INF_ID, 'CAPTURE_MAX_XML_BYTES',
                   '33554432'))                               AS capture_max_xml_bytes,
               TO_NUMBER(MI_Prp.get_Inf_Property(
                   i.INF_ID, 'CAPTURE_MAX_ZIP_BYTES',
                   '33554432'))                               AS capture_max_zip_bytes,
               TO_NUMBER(MI_Prp.get_Inf_Property(
                   i.INF_ID, 'CAPTURE_MAX_BATCHES', '10'))    AS capture_max_batches
          FROM XXI.MI_INF i
         WHERE i.WSP_ID = 600
        """
        )
        }
)
public class InfConfig
{
   private int infId;
   private boolean enabled = true;

   // Настройки регистрации XML из NI_OUTFILES.
   private String capturePredicate;
   private int captureMaxFiles = 10;
   private long captureMaxXmlBytes = 32L * 1024 * 1024;
   private int captureMaxZipBytes = 32 * 1024 * 1024;
   private int captureMaxBatches = 10;

   @Id
   @Column(name = "inf_id")
   public Integer getInfId() { return infId == 0 ? null : infId; }
   public void setInfId(Integer value) { infId = value == null ? 0 : value; }
   public int infId() { return infId; }

   @Column(name = "enabled")
   public Integer getEnabled() { return enabled ? 1 : 0; }
   public void setEnabled(Integer value) { enabled = value != null && value != 0; }
   public boolean enabled() { return enabled; }

   @Column(name = "capture_predicate")
   public String getCapturePredicate() { return capturePredicate; }
   public void setCapturePredicate(String value) { capturePredicate = value; }
   public String capturePredicate() { return capturePredicate; }

   @Column(name = "capture_max_files")
   public Integer getCaptureMaxFiles() { return captureMaxFiles; }
   public void setCaptureMaxFiles(Integer value) { captureMaxFiles = value == null ? 10 : value; }
   public int captureMaxFiles() { return captureMaxFiles; }

   @Column(name = "capture_max_xml_bytes")
   public Long getCaptureMaxXmlBytes() { return captureMaxXmlBytes; }
   public void setCaptureMaxXmlBytes(Long value) { captureMaxXmlBytes = value == null ? 32L * 1024 * 1024 : value; }
   public long captureMaxXmlBytes() { return captureMaxXmlBytes; }

   @Column(name = "capture_max_zip_bytes")
   public Integer getCaptureMaxZipBytes() { return captureMaxZipBytes; }
   public void setCaptureMaxZipBytes(Integer value) { captureMaxZipBytes = value == null ? 32 * 1024 * 1024 : value; }
   public int captureMaxZipBytes() { return captureMaxZipBytes; }

   @Column(name = "capture_max_batches")
   public Integer getCaptureMaxBatches() { return captureMaxBatches; }
   public void setCaptureMaxBatches(Integer value) { captureMaxBatches = value == null ? 10 : value; }
   public int captureMaxBatches() { return captureMaxBatches; }
}
