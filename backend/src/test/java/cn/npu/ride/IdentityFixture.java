package cn.npu.ride;

import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

/** 仅供订单、调度及资金测试准备待审核资料。实际照片与证件上传走 IdentityWorkflowTest。 */
final class IdentityFixture {
    static void submit(JdbcTemplate db, long id, String plate, String type) {
        submit(db, id, plate, type, "XIAN");
    }

    static void submit(JdbcTemplate db, long id, String plate, String type, String city) {
        byte[] marker = {1};
        db.update(
            """
                INSERT INTO driver_applications(driver_id,real_name,identity_number,licence_number,registration_number,
                  identity_expiry,licence_expiry,registration_expiry,plate_no,vehicle_type,city_code,brand,model,color,state)
                VALUES(?,'测试司机',?,?,?,'2099-12-31','2099-12-31','2099-12-31',?,?,?,'测试品牌','车型甲','白色','PENDING')
                """,
            id, marker, marker, marker, plate, type, city);
        for (String purpose : IdentityImages.PAGES) {
            db.update("INSERT INTO ride_images(id,owner_id,purpose,photo) VALUES (?,?,?,?)",
                UUID.randomUUID().toString(), id, purpose, marker);
        }
    }
}
