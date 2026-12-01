create table recipient_settings (
    id UUID not null,
    recipient_id varchar(255) not null,
    token_id varchar(255) not null,
    enabled boolean not null default true,
    deleted boolean not null default false,
    handle_donations boolean not null default false,
    handle_subscriptions boolean not null default false,
    handle_purchases boolean not null default false,
    trigger_alerts boolean not null default false,
    trigger_donaton boolean not null default false,
    trigger_reel boolean not null default false,
    add_to_goal boolean not null default false,
    count_in_top boolean not null default false,
    subscriptions_trigger_alerts boolean not null default false,
    subscriptions_trigger_donaton boolean not null default false,
    subscriptions_trigger_reel boolean not null default false,
    subscriptions_add_to_goal boolean not null default false,
    subscriptions_count_in_top boolean not null default false,
    purchases_trigger_alerts boolean not null default false,
    purchases_trigger_donaton boolean not null default false,
    purchases_trigger_reel boolean not null default false,
    purchases_add_to_goal boolean not null default false,
    purchases_count_in_top boolean not null default false
);

create unique index recipient_settings_token_id_idx
    on recipient_settings (token_id);
