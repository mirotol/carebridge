-- A rejected message can now point to an earlier one too: it used the same control ID for other content.
alter table inbound_message
    drop constraint inbound_message_duplicate_names_original,
    add constraint inbound_message_duplicate_names_original
        check (case status
                   when 'DUPLICATE' then duplicate_of is not null
                   when 'REJECTED' then true
                   else duplicate_of is null
               end);
