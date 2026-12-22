alter table inbound_message
    drop constraint inbound_message_type_known,
    add constraint inbound_message_type_known
        check (type in ('ADMISSION', 'PATIENT_UPDATE', 'DISCHARGE', 'DISCHARGE_CANCELLED', 'ADMISSION_CANCELLED',
                        'PATIENT_MERGE', 'LAB_RESULTS'));
