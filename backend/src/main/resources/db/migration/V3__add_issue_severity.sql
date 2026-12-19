-- Issues can now be warnings. Every issue recorded so far caused a rejection.
update inbound_message
set issues = (select jsonb_agg(issue || '{"severity": "ERROR"}') from jsonb_array_elements(issues) issue)
where issues <> '[]';
