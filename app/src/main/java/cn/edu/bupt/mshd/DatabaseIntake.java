package cn.edu.bupt.mshd;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.DriverManager;
import java.sql.SQLException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class DatabaseIntake {
    private final String jdbcUrl;
    private final String username;
    private final String password;
    private final ObjectMapper json;

    DatabaseIntake(@Value("${mshd.source-jdbc-url:}") String jdbcUrl,
                   @Value("${mshd.source-username:}") String username,
                   @Value("${mshd.source-password:}") String password,ObjectMapper json) {
        this.jdbcUrl=jdbcUrl;
        this.username=username;
        this.password=password;
        this.json=json;
    }

    ArrayNode read(long after, int size) {
        if (jdbcUrl.isBlank()) throw ApiProblem.invalid("管理员尚未配置只读数据库导入源");
        if (after<0 || size<1 || size>IngestService.MAX_ITEMS) throw ApiProblem.invalid("游标或条数超限");
        var items=json.createArrayNode();
        try (var connection=DriverManager.getConnection(jdbcUrl,username,password)) {
            connection.setReadOnly(true);
            try (var query=connection.prepareStatement("""
                    SELECT source_id,business_code,description,indicator_value,unit,observed_at,reported_at,
                           longitude,latitude,coordinate_source FROM mshd_disaster_source
                    WHERE source_id>? ORDER BY source_id LIMIT ?
                    """)) {
                query.setQueryTimeout(12);
                query.setLong(1,after);
                query.setInt(2,size);
                try (var rs=query.executeQuery()) {
                    while(rs.next()) {
                        ObjectNode row=items.addObject();
                        row.put("line_no",items.size()).put("source_id",rs.getLong("source_id"));
                        Object code=rs.getObject("business_code");
                        if (code instanceof String text) row.put("business_code",text);
                        else if (code!=null) row.putObject("business_code").put("original_display",code.toString());
                        for(String field:new String[]{"description","indicator_value","unit","observed_at","reported_at","coordinate_source"}) {
                            String value=rs.getString(field);
                            if(value!=null) row.put(field,value);
                        }
                        for (String key:new String[]{"latitude","longitude"}) {
                            var value=rs.getBigDecimal(key);
                            if (value!=null) row.put(key,value);
                        }
                    }
                }
            }
        } catch(SQLException e) {
            throw new ApiProblem(org.springframework.http.HttpStatus.BAD_GATEWAY,"SOURCE_UNAVAILABLE","无法读取已配置的灾情来源");
        }
        return items;
    }
}
