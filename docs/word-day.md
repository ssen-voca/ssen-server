# 단어 Day 저장 계약

이슈 #53. `word.payload` JSONB에 선택 문자열 `day`를 저장합니다. `chapter`는 Week, `number`는 단어 번호입니다.

```json
{"id":"example", "word":"insight", "chapter":"Week 1", "day":"Day 2", "number":58, "meanings":["통찰력"], "synonyms":["understanding"], "details":{"example":"", "exampleKo":"", "exampleMeaning":""}}
```

- Day는 생략 가능하며 빈 문자열도 미지정으로 취급합니다. 문자열은 100자 이내입니다. null·숫자·배열·객체는 허용하지 않습니다.
- 일반 단어 등록/수정, 교사 업로드, 관리자 일괄 편집에서 동일하게 검증합니다.
- 관리자 조회 및 학생 `/api/me/words`는 저장한 Day를 반환합니다. Day 변경은 기존 단어 ID를 유지합니다.
- 기존 Day 없는 JSONB 문서는 그대로 호환됩니다. 별도 SQL 열·Flyway 변경이나 운영 데이터 일괄 갱신은 필요하지 않습니다.
