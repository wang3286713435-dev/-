package com.zhuoyu.delivery.datasteward.nas.metadata;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import static com.zhuoyu.delivery.datasteward.nas.metadata.MetadataFailure.Reason.*;

/** Strict, bounded, versioned text format. No lenient POJO coercion or arbitrary extension fields. */
public final class ProjectMetadataCodec {
    public static final int MAX_BYTES = 16 * 1024;
    private static final Set<String> FIELDS=Set.of("documentType","schemaVersion","projectId","projectCode",
        "projectName","projectProgressPercent","budgetAmount","currencyCode","contractClientName",
        "responsiblePerson","plannedStartDate","plannedDeliveryDate","version","updatedAt");
    private final ObjectMapper mapper;
    public ProjectMetadataCodec(ObjectMapper mapper) {
        var factory=JsonFactory.builder().streamReadConstraints(StreamReadConstraints.builder()
            .maxNestingDepth(4).maxNumberLength(32).maxStringLength(2048).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
        this.mapper=Objects.requireNonNull(mapper).copyWith(factory).deactivateDefaultTyping()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(SerializationFeature.INDENT_OUTPUT);
    }
    public byte[] encode(ProjectMetadataDocument d) throws MetadataFailure {
        try {
            var value=validated(d);ObjectNode n=mapper.createObjectNode();
            n.put("documentType",ProjectMetadataDocument.DOCUMENT_TYPE);n.put("schemaVersion",value.schemaVersion());
            n.put("projectId",value.projectId());n.put("projectCode",value.projectCode());n.put("projectName",value.projectName());
            n.put("projectProgressPercent",value.projectProgressPercent());n.put("budgetAmount",value.budgetAmount());
            n.put("currencyCode",value.currencyCode());n.put("contractClientName",value.contractClientName());
            n.put("responsiblePerson",value.responsiblePerson());
            n.put("plannedStartDate",value.plannedStartDate()==null?null:value.plannedStartDate().toString());
            n.put("plannedDeliveryDate",value.plannedDeliveryDate()==null?null:value.plannedDeliveryDate().toString());
            n.put("version",value.version());n.put("updatedAt",value.updatedAt().toString());
            byte[] raw=mapper.writeValueAsBytes(n);require(raw.length<MAX_BYTES,DOCUMENT_TOO_LARGE);
            byte[] bytes=java.util.Arrays.copyOf(raw,raw.length+1);bytes[raw.length]='\n';return bytes;
        } catch(MetadataFailure rejected) { throw rejected; }
        catch(Exception rejected) { throw new MetadataFailure(INVALID_DOCUMENT); }
    }
    public ProjectMetadataDocument decode(byte[] bytes) throws MetadataFailure {
        require(bytes!=null && bytes.length>0,INVALID_DOCUMENT);
        require(bytes.length<=MAX_BYTES,DOCUMENT_TOO_LARGE);
        try {
            // Explicit UTF-8 validation also rejects overlong and truncated byte sequences.
            String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            JsonNode n=mapper.readerFor(JsonNode.class).readValue(text);
            require(n!=null && n.isObject(),INVALID_DOCUMENT);
            var keys=new HashSet<String>();n.fieldNames().forEachRemaining(keys::add);require(keys.equals(FIELDS),INVALID_DOCUMENT);
            require(ProjectMetadataDocument.DOCUMENT_TYPE.equals(text(n,"documentType",false,40)),INVALID_DOCUMENT);
            long schema=positiveInteger(n.get("schemaVersion"));require(schema==1,UNSUPPORTED_SCHEMA);
            String when=text(n,"updatedAt",false,32);require(when.endsWith("Z"),INVALID_DOCUMENT);
            return validated(new ProjectMetadataDocument((int)schema,positiveInteger(n.get("projectId")),
                text(n,"projectCode",false,64),text(n,"projectName",false,255),decimal(n.get("projectProgressPercent")),
                decimal(n.get("budgetAmount")),text(n,"currencyCode",true,3),text(n,"contractClientName",true,255),
                text(n,"responsiblePerson",true,255),date(n,"plannedStartDate"),date(n,"plannedDeliveryDate"),
                positiveInteger(n.get("version")),Instant.parse(when)));
        } catch(MetadataFailure rejected) { throw rejected; }
        catch(Exception rejected) { throw new MetadataFailure(INVALID_DOCUMENT); }
    }
    private ProjectMetadataDocument validated(ProjectMetadataDocument d) throws MetadataFailure {
        require(d!=null,INVALID_DOCUMENT);require(d.schemaVersion()==1,UNSUPPORTED_SCHEMA);
        require(d.projectId()>0 && d.version()>0 && d.updatedAt()!=null,INVALID_DOCUMENT);
        validText(d.projectCode(),false,64);validText(d.projectName(),false,255);
        validText(d.currencyCode(),true,3);validText(d.contractClientName(),true,255);validText(d.responsiblePerson(),true,255);
        require(d.currencyCode()==null || d.currencyCode().matches("[A-Z]{3}"),INVALID_DOCUMENT);
        validDate(d.plannedStartDate());validDate(d.plannedDeliveryDate());
        require(d.plannedStartDate()==null || d.plannedDeliveryDate()==null
            || !d.plannedStartDate().isAfter(d.plannedDeliveryDate()),INVALID_DOCUMENT);
        int year=d.updatedAt().atOffset(ZoneOffset.UTC).getYear();require(year>=1 && year<=9999,INVALID_DOCUMENT);
        BigDecimal progress=amount(d.projectProgressPercent(),3);
        require(progress==null || progress.compareTo(new BigDecimal("100"))<=0,INVALID_DOCUMENT);
        return new ProjectMetadataDocument(1,d.projectId(),d.projectCode(),d.projectName(),progress,
            amount(d.budgetAmount(),16),d.currencyCode(),d.contractClientName(),d.responsiblePerson(),
            d.plannedStartDate(),d.plannedDeliveryDate(),d.version(),d.updatedAt());
    }
    private static BigDecimal amount(BigDecimal value,int integerDigits) throws MetadataFailure {
        if(value==null)return null;
        require(value.signum()>=0 && value.precision()<=64,INVALID_DOCUMENT);
        if(value.signum()==0)return BigDecimal.ZERO.setScale(2);
        BigDecimal normalized=value.stripTrailingZeros();
        require(normalized.scale()<=2 && normalized.scale()>=-integerDigits
            && (long)normalized.precision()-normalized.scale()<=integerDigits,INVALID_DOCUMENT);
        try{return normalized.setScale(2,RoundingMode.UNNECESSARY);}
        catch(ArithmeticException invalid){throw new MetadataFailure(INVALID_DOCUMENT);}
    }
    private static BigDecimal decimal(JsonNode value) throws MetadataFailure {
        if(value.isNull())return null;require(value.isNumber(),INVALID_DOCUMENT);
        return value.decimalValue();
    }
    private static long positiveInteger(JsonNode value) throws MetadataFailure {
        require(value!=null && value.isIntegralNumber() && value.canConvertToLong() && value.longValue()>0,INVALID_DOCUMENT);
        return value.longValue();
    }
    private static String text(JsonNode n,String field,boolean nullable,int maximum) throws MetadataFailure {
        JsonNode value=n.get(field);if(value.isNull()){require(nullable,INVALID_DOCUMENT);return null;}
        require(value.isTextual(),INVALID_DOCUMENT);String result=value.textValue();validText(result,nullable,maximum);return result;
    }
    private static void validText(String value,boolean nullable,int maximum) throws MetadataFailure {
        if(value==null){require(nullable,INVALID_DOCUMENT);return;}
        require(!value.isBlank() && value.length()<=maximum && value.equals(value.strip()),INVALID_DOCUMENT);
        require(value.codePoints().noneMatch(c->Character.isISOControl(c)),INVALID_DOCUMENT);
        require(StandardCharsets.UTF_8.newEncoder().canEncode(value),INVALID_DOCUMENT);
    }
    private static LocalDate date(JsonNode n,String name) throws MetadataFailure {
        String text=text(n,name,true,10);if(text==null)return null;
        require(text.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"),INVALID_DOCUMENT);
        LocalDate result=LocalDate.parse(text);validDate(result);return result;
    }
    private static void validDate(LocalDate date) throws MetadataFailure {
        require(date==null || date.getYear()>=1 && date.getYear()<=9999,INVALID_DOCUMENT);
    }
    private static void require(boolean valid,MetadataFailure.Reason reason) throws MetadataFailure {
        if(!valid)throw new MetadataFailure(reason);
    }
}
