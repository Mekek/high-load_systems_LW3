package ifmo.poster.user.repository;

import ifmo.poster.user.entity.RevokedRefreshToken;
import java.time.Instant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Репозиторий для отслеживания погашенных refresh-токенов и очистки просроченных записей. */
public interface RevokedRefreshTokenRepository extends JpaRepository<RevokedRefreshToken, String> {

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("DELETE FROM RevokedRefreshToken t WHERE t.expiresAt < :now")
    int deleteAllExpiredBefore(@Param("now") Instant now);
}
