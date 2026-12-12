/******************************************************************************
 * Product: iDempiere ERP & CRM Smart Business Solution                       *
 * Copyright (C) 1999-2012 ComPiere, Inc. All Rights Reserved.                *
 * This program is free software, you can redistribute it and/or modify it    *
 * under the terms version 2 of the GNU General Public License as published   *
 * by the Free Software Foundation. This program is distributed in the hope   *
 * that it will be useful, but WITHOUT ANY WARRANTY, without even the implied *
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.           *
 * See the GNU General Public License for more details.                       *
 * You should have received a copy of the GNU General Public License along    *
 * with this program, if not, write to the Free Software Foundation, Inc.,    *
 * 59 Temple Place, Suite 330, Boston, MA 02111-1307 USA.                     *
 * For the text or an alternative of this public license, you may reach us    *
 * ComPiere, Inc., 2620 Augustine Dr. #245, Santa Clara, CA 95054, USA        *
 * or via info@compiere.org or http://www.compiere.org/license.html           *
 *****************************************************************************/
/** Generated Interface for AIG_SecurityViolation (CLD-2546) */
package com.cloudempiere.ai.model;

import java.math.BigDecimal;
import java.sql.Timestamp;

import org.compiere.util.KeyNamePair;

@SuppressWarnings("all")
public interface I_AIG_SecurityViolation
{

    /** TableName=AIG_SecurityViolation */
    public static final String Table_Name = "AIG_SecurityViolation";

    /** AD_Table_ID=800362 */
    public static final int Table_ID = 800362;

    KeyNamePair Model = new KeyNamePair(Table_ID, Table_Name);

    /** AccessLevel = 6 - System - Client
     */
    BigDecimal accessLevel = BigDecimal.valueOf(6);

    /** Column name AD_Client_ID */
    public static final String COLUMNNAME_AD_Client_ID = "AD_Client_ID";
	public int getAD_Client_ID();

    /** Column name AD_Org_ID */
    public static final String COLUMNNAME_AD_Org_ID = "AD_Org_ID";
	public void setAD_Org_ID (int AD_Org_ID);
	public int getAD_Org_ID();

    /** Column name Created */
    public static final String COLUMNNAME_Created = "Created";
	public Timestamp getCreated();

    /** Column name CreatedBy */
    public static final String COLUMNNAME_CreatedBy = "CreatedBy";
	public int getCreatedBy();

    /** Column name IsActive */
    public static final String COLUMNNAME_IsActive = "IsActive";
	public void setIsActive (boolean IsActive);
	public boolean isActive();

    /** Column name Updated */
    public static final String COLUMNNAME_Updated = "Updated";
	public Timestamp getUpdated();

    /** Column name UpdatedBy */
    public static final String COLUMNNAME_UpdatedBy = "UpdatedBy";
	public int getUpdatedBy();

    /** Column name AD_Role_ID */
    public static final String COLUMNNAME_AD_Role_ID = "AD_Role_ID";

	/** Set Role */
	public void setAD_Role_ID (int AD_Role_ID);

	/** Get Role */
	public int getAD_Role_ID();

    /** Column name AD_User_ID */
    public static final String COLUMNNAME_AD_User_ID = "AD_User_ID";

	/** Set User/Contact */
	public void setAD_User_ID (int AD_User_ID);

	/** Get User/Contact */
	public int getAD_User_ID();

    /** Column name AIG_Provider_ID */
    public static final String COLUMNNAME_AIG_Provider_ID = "AIG_Provider_ID";

	/** Set AI Provider */
	public void setAIG_Provider_ID (int AIG_Provider_ID);

	/** Get AI Provider */
	public int getAIG_Provider_ID();

    /** Column name AIG_QueryAudit_ID */
    public static final String COLUMNNAME_AIG_QueryAudit_ID = "AIG_QueryAudit_ID";

	/** Set AI Query Audit */
	public void setAIG_QueryAudit_ID (int AIG_QueryAudit_ID);

	/** Get AI Query Audit */
	public int getAIG_QueryAudit_ID();

    /** Column name AIG_SecurityViolation_ID */
    public static final String COLUMNNAME_AIG_SecurityViolation_ID = "AIG_SecurityViolation_ID";

	/** Set AI Security Violation */
	public void setAIG_SecurityViolation_ID (int AIG_SecurityViolation_ID);

	/** Get AI Security Violation */
	public int getAIG_SecurityViolation_ID();

    /** Column name AIG_SecurityViolation_UU */
    public static final String COLUMNNAME_AIG_SecurityViolation_UU = "AIG_SecurityViolation_UU";

	/** Set AIG_SecurityViolation_UU */
	public void setAIG_SecurityViolation_UU (String AIG_SecurityViolation_UU);

	/** Get AIG_SecurityViolation_UU */
	public String getAIG_SecurityViolation_UU();

    /** Column name AIGPermissionDeniedReason */
    public static final String COLUMNNAME_AIGPermissionDeniedReason = "AIGPermissionDeniedReason";

	/** Set Permission Denied Reason */
	public void setAIGPermissionDeniedReason (String AIGPermissionDeniedReason);

	/** Get Permission Denied Reason */
	public String getAIGPermissionDeniedReason();

    /** Column name AIGViolationSource */
    public static final String COLUMNNAME_AIGViolationSource = "AIGViolationSource";

	/** Set Violation Source */
	public void setAIGViolationSource (String AIGViolationSource);

	/** Get Violation Source */
	public String getAIGViolationSource();

    /** Column name AIGViolationType */
    public static final String COLUMNNAME_AIGViolationType = "AIGViolationType";

	/** Set Violation Type */
	public void setAIGViolationType (String AIGViolationType);

	/** Get Violation Type */
	public String getAIGViolationType();
}
